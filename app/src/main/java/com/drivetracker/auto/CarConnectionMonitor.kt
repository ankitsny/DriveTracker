package com.drivetracker.auto

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.car.app.connection.CarConnection
import android.Manifest
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.drivetracker.MainActivity
import com.drivetracker.sensors.DriveTrackingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Watches the Android Auto connection for the whole process and applies the trip rules:
 *  - connected    → start a trip if none, resume if paused, otherwise do nothing
 *  - disconnected → if a trip is running, ask the user whether to stop it
 */
object CarConnectionMonitor {
    private const val TAG = "CarConnectionMonitor"
    private const val PREFS = "settings"
    const val KEY_AUTO_START = "auto_start_android_auto"
    private const val START_PROMPT_ID = 1003

    private var started = false

    /** True while the DriveTracker screen is shown on the car display (host-bound, foreground). */
    @Volatile var carScreenActive = false

    /** Background location granted: needed to start tracking with nothing open (Android 10+). */
    fun hasBackgroundLocation(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Not battery-optimised: lets Android 12+ start the service from the background. */
    fun isIgnoringBatteryOptimizations(context: Context) =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(context.packageName)

    /** Everything needed for a fully hands-free start while the phone is in your pocket. */
    fun isHandsFreeReady(context: Context) =
        DriveTrackingService.hasLocationPermission(context) &&
            hasBackgroundLocation(context) && isIgnoringBatteryOptimizations(context)

    private fun isAppVisible(): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }
    private var lastConnected: Boolean? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    fun isAutoStartEnabled(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_START, true)

    fun setAutoStartEnabled(context: Context, enabled: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_START, enabled).apply()

    /** Idempotent. Called from Application.onCreate and from the wake-up receiver. */
    fun start(context: Context) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            if (started) return@post
            started = true
            CarConnection(app).type.observeForever { type ->
                Log.i(TAG, "car connection type=$type")
                onConnectionChanged(app, type == CarConnection.CONNECTION_TYPE_PROJECTION)
            }
        }
    }

    /** Also used by the Android Auto session (which proves we're connected) and the debug receiver. */
    fun onConnectionChanged(context: Context, connected: Boolean) {
        val was = lastConnected
        lastConnected = connected
        _connected.value = connected
        if (was == connected) return
        if (connected) handleConnected(context)
        else if (was == true) handleDisconnected(context)
    }

    /** The user opened DriveTracker on the car display: we're host-bound, so start/resume now. */
    fun onCarScreenOpened(context: Context) {
        lastConnected = true
        _connected.value = true
        handleConnected(context)
    }

    private fun handleConnected(context: Context) {
        cancelStartPrompt(context)
        if (!isAutoStartEnabled(context)) return
        val tracking = DriveTrackingService.isTracking.value
        val paused = DriveTrackingService.isPaused.value
        if (tracking && !paused) {
            // Trip already running: leave it alone, but clear any pending "stop?" prompt.
            DriveTrackingService.keepTracking(context)
            return
        }
        if (!DriveTrackingService.hasLocationPermission(context)) {
            postStartPrompt(context, "Open DriveTracker on your phone once to allow location.")
            return
        }
        // Silent start only when the OS will allow it; otherwise a one-tap prompt (phone + car).
        val canSilentStart = carScreenActive || isAppVisible() || isHandsFreeReady(context)
        if (!canSilentStart) {
            Log.i(TAG, "silent start not allowed (bgLoc=${hasBackgroundLocation(context)} " +
                "battOpt=${!isIgnoringBatteryOptimizations(context)}); prompting")
            postStartPrompt(context, if (paused) "Tap to resume your paused trip." else "Tap to start tracking this drive.")
            return
        }
        try {
            // Service decides: start if idle, resume if paused.
            androidx.core.content.ContextCompat.startForegroundService(
                context, DriveTrackingService.intent(context, DriveTrackingService.ACTION_CAR_CONNECTED)
            )
            Log.i(TAG, "auto-start sent (tracking=$tracking paused=$paused)")
        } catch (e: Exception) {
            // Android 12+ blocks starting a foreground service while the app is in the
            // background. Fall back to a one-tap notification (tapping it is allowed to start).
            val blocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            Log.w(TAG, "auto-start blocked=$blocked", e)
            postStartPrompt(context, if (paused) "Tap to resume your paused trip." else "Tap to start tracking this drive.")
        }
    }

    private fun handleDisconnected(context: Context) {
        cancelStartPrompt(context)
        if (DriveTrackingService.isTracking.value) {
            // The service is in the foreground, so a plain startService is allowed.
            context.startService(DriveTrackingService.intent(context, DriveTrackingService.ACTION_CAR_DISCONNECTED))
        }
    }

    fun postStartPrompt(context: Context, text: String) {
        DriveTrackingService.createNotificationChannels(context)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val startIntent = DriveTrackingService.intent(context, DriveTrackingService.ACTION_CAR_CONNECTED)
        val start = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            PendingIntent.getForegroundService(context, 31, startIntent, flags)
        else PendingIntent.getService(context, 31, startIntent, flags)
        val open = PendingIntent.getActivity(context, 32, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val canStart = DriveTrackingService.hasLocationPermission(context)
        val n = NotificationCompat.Builder(context, DriveTrackingService.PROMPT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Android Auto connected")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(if (canStart) start else open)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .apply { if (canStart) addAction(0, if (DriveTrackingService.isPaused.value) "Resume trip" else "Start trip", start) }
            // Also show it as a heads-up on the Android Auto screen.
            .extend(
                CarAppExtender.Builder()
                    .setContentTitle("DriveTracker")
                    .setContentText(text)
                    .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
                    .apply {
                        if (canStart) {
                            setContentIntent(start)
                            addAction(0, if (DriveTrackingService.isPaused.value) "Resume" else "Start trip", start)
                        }
                    }
                    .build()
            )
            .build()
        try {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(START_PROMPT_ID, n)
        } catch (e: SecurityException) {
            Log.w(TAG, "notifications not permitted", e)
        }
    }

    fun cancelStartPrompt(context: Context) =
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(START_PROMPT_ID)
}

/**
 * Wakes the process so [CarConnectionMonitor] can query the current state. Listed in the
 * manifest for the Car App Library's connection broadcast, boot, and app updates.
 */
class CarConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("CarConnectionReceiver", "wake: ${intent.action}")
        val pending = goAsync()
        CarConnectionMonitor.start(context)
        // Give the async content-provider query time to answer before the process may be cached.
        Handler(Looper.getMainLooper()).postDelayed({ pending.finish() }, 5_000L)
    }
}
