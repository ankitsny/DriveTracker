package com.drivetracker.sensors

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Build
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.drivetracker.MainActivity
import com.drivetracker.data.model.DriveDataPoint
import com.drivetracker.data.model.DriveSession
import com.drivetracker.data.model.LiveDriveData
import com.drivetracker.data.repo.DriveRepository
import com.google.android.gms.location.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Foreground service that records a trip. Every command arrives as an Intent
 * (see the `ACTION_*` constants and the static helpers in the companion), so the
 * phone UI, the Android Auto screen, notification buttons and the car-connection
 * monitor all drive it the same way.
 */
@AndroidEntryPoint
class DriveTrackingService : Service(), SensorEventListener {

    @Inject lateinit var repository: DriveRepository

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var sensorManager: SensorManager
    private lateinit var locationHandlerThread: HandlerThread
    private lateinit var sensorHandlerThread: HandlerThread

    // Session tracking state
    private var sessionStartTime = 0L
    private var tripName = ""
    private var autoStarted = false
    private var lastLocation: Location? = null
    private var totalDistanceM = 0f
    private var stoppedTimeMs = 0L
    private var lastStopStart = 0L
    private var isStopped = true
    private var stopsCount = 0
    private var stopCandidateStart = 0L   // time we first dropped below STOP_ENTRY_KMH
    private var topSpeedKmh = 0f

    // Stop detection thresholds
    private val STOP_ENTRY_KMH = 3f        // below this → candidate for stop
    private val STOP_EXIT_KMH  = 7f        // above this → definitely moving again
    private val STOP_MIN_MS    = 4_000L    // must hold still for 4 s to count as a stop

    private var pauseStartTime = 0L
    private var totalPausedTimeMs = 0L

    // 0-100 tracking
    private var was0 = false
    private var accelStartTime = 0L
    private var best0to100Ms = 0L

    /** Orientation-independent event detector. Guarded by [detectorLock] (sensor + GPS threads). */
    private var detector = DrivingEventDetector()
    private val detectorLock = Any()

    // Ring buffer for live charts (max 200 points, in RAM)
    private val recentPoints = ArrayDeque<DriveDataPoint>(200)
    private val CHART_BUFFER_SIZE = 200

    // Batch flush buffer for DB streaming writes
    private val pendingFlush = mutableListOf<DriveDataPoint>()
    private val FLUSH_BATCH_SIZE = 30

    // Session ID resolved asynchronously after DB insert
    private var sessionIdDeferred: CompletableDeferred<Long>? = null

    override fun onBind(intent: Intent): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        locationHandlerThread = HandlerThread("LocationHandlerThread").also { it.start() }
        sensorHandlerThread = HandlerThread("SensorHandlerThread").also { it.start() }
        createNotificationChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTracking(autoStarted = intent.getBooleanExtra(EXTRA_AUTO, false))
            ACTION_STOP -> stopTrackingAndSave()
            ACTION_PAUSE -> pauseTracking()
            ACTION_RESUME -> resumeTracking()
            ACTION_CAR_CONNECTED -> onCarConnected()
            ACTION_CAR_DISCONNECTED -> onCarDisconnected()
            ACTION_KEEP_TRACKING -> dismissStopPrompt()
            null -> {
                // Restarted by the system after the process was killed mid-trip. The in-memory
                // state is gone; the points already flushed to the DB are kept.
                if (!_isTracking.value) stopSelf()
            }
        }
        if (!_isTracking.value && intent?.action != ACTION_STOP) {
            // Nothing to do (e.g. "pause" with no trip). A command sent with
            // startForegroundService must still call startForeground() once or the system
            // crashes the app, so promote briefly and go away.
            try { promoteToForeground() } catch (e: Exception) { Log.w(TAG, "promote failed", e) }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- car connection

    /** Android Auto connected: start if idle, resume if paused, otherwise leave it alone. */
    private fun onCarConnected() {
        dismissStopPrompt()
        when {
            !_isTracking.value -> startTracking(autoStarted = true)
            _isPaused.value -> {
                com.drivetracker.auto.CarConnectionMonitor.cancelStartPrompt(this)
                promoteToForeground(); resumeTracking()
            }
            else -> promoteToForeground() // already running — nothing to do
        }
    }

    /** Android Auto disconnected: never stop silently — ask the user. */
    private fun onCarDisconnected() {
        if (!_isTracking.value) return
        promoteToForeground()
        _stopPrompt.value = true
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val stop = PendingIntent.getService(
            this, 11, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val keep = PendingIntent.getService(
            this, 12, intent(this, ACTION_KEEP_TRACKING), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 13, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, PROMPT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Android Auto disconnected")
            .setContentText("Stop and save this trip?  ${"%.1f".format(totalDistanceM / 1000f)} km so far")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Stop & save", stop)
            .addAction(0, "Keep tracking", keep)
            .build()
        nm.notify(PROMPT_NOTIFICATION_ID, n)
    }

    private fun dismissStopPrompt() {
        _stopPrompt.value = false
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(PROMPT_NOTIFICATION_ID)
    }

    // ---------------------------------------------------------------- lifecycle

    /** @return true if we're now a *location* foreground service and may track. */
    private fun promoteToForeground(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(0f, 0f)); return true
        }
        return try {
            if (!hasLocationPermission(this)) throw SecurityException("no location permission")
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(0f, 0f), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
            true
        } catch (e: Exception) {
            // Android 14+: started from the background without "Allow all the time" location.
            // Satisfy the startForegroundService contract with a type the OS always accepts,
            // then the caller gives up and asks the user to tap instead.
            Log.w(TAG, "location FGS refused: ${e.message}")
            try {
                ServiceCompat.startForeground(
                    this, NOTIFICATION_ID, buildNotification(0f, 0f),
                    if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
                )
            } catch (e2: Exception) { Log.w(TAG, "fallback promote failed", e2) }
            false
        }
    }

    private fun startTracking(autoStarted: Boolean) {
        if (_isTracking.value) { promoteToForeground(); return }
        if (!hasLocationPermission(this)) {
            Log.w(TAG, "startTracking: no location permission")
            return
        }
        if (!promoteToForeground()) {
            com.drivetracker.auto.CarConnectionMonitor.postStartPrompt(
                this, "Tap to start tracking this drive."
            )
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        com.drivetracker.auto.CarConnectionMonitor.cancelStartPrompt(this)
        resetSessionState()
        _isTracking.value = true
        this.autoStarted = autoStarted
        sessionStartTime = System.currentTimeMillis()
        tripName = generateTripName()
        lastStopStart = sessionStartTime
        _isPaused.value = false

        // Insert a skeletal session immediately to get sessionId
        val deferred = CompletableDeferred<Long>()
        sessionIdDeferred = deferred
        serviceScope.launch {
            val id = repository.saveSession(DriveSession(tripName = tripName, autoStarted = autoStarted))
            deferred.complete(id)
        }

        startLocationUpdates()
        startSensorUpdates()
    }

    private fun stopTrackingAndSave() {
        dismissStopPrompt()
        if (!_isTracking.value) { stopSelf(); return }
        val now = System.currentTimeMillis()
        if (_isPaused.value) totalPausedTimeMs += (now - pauseStartTime)
        if (isStopped && lastStopStart > 0L) stoppedTimeMs += (now - lastStopStart)
        _isTracking.value = false
        _isPaused.value = false
        stopLocationUpdates()
        stopSensorUpdates()

        val d = synchronized(detectorLock) { detector }
        val finalSession = DriveSession(
            distanceKm = totalDistanceM / 1000f,
            durationMs = now - sessionStartTime - totalPausedTimeMs,
            stoppedTimeMs = stoppedTimeMs,
            topSpeedKmh = topSpeedKmh,
            leftTurns = d.leftTurns,
            rightTurns = d.rightTurns,
            brakeEvents = d.hardBrakes,
            sharpTurns = d.sharpTurns,
            hardAccelEvents = d.hardAccels,
            maxDecelerationMs2 = d.maxDecelMs2,
            maxAccelerationMs2 = d.maxAccelMs2,
            peakGForce = d.peakG,
            topCornerSpeedKmh = d.topCornerSpeedKmh,
            best0to100Ms = best0to100Ms,
            safetyScore = calculateSafetyScore(d),
            tripName = tripName,
            autoStarted = autoStarted
        )

        // Snapshot mutable state NOW before resetSessionState() wipes it
        val deferredSnapshot = sessionIdDeferred
        val remainingPoints = pendingFlush.toList()

        resetSessionState()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)

        // The final write runs in an app-wide scope: stopSelf() → onDestroy() cancels
        // serviceScope, which previously killed this write and left trips with zeros.
        persistScope.launch {
            try {
                val sessionId = deferredSnapshot?.await() ?: return@launch
                if (remainingPoints.isNotEmpty()) {
                    repository.saveDataPoints(remainingPoints.map { it.copy(sessionId = sessionId) })
                }
                repository.updateSession(finalSession.copy(id = sessionId))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save trip", e)
            }
        }
        stopSelf()
    }

    private fun pauseTracking() {
        if (_isTracking.value && !_isPaused.value) {
            _isPaused.value = true
            pauseStartTime = System.currentTimeMillis()
            synchronized(detectorLock) { detector.onPaused() }
        }
    }

    private fun resumeTracking() {
        if (_isPaused.value) {
            _isPaused.value = false
            totalPausedTimeMs += (System.currentTimeMillis() - pauseStartTime)
            // Don't add the straight-line distance covered while paused.
            lastLocation = null
        }
    }

    // ---------------------------------------------------------------- location

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (_isPaused.value || !_isTracking.value) return
            val location = result.lastLocation ?: return
            val speedKmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
            val accurate = location.hasAccuracy() && location.accuracy < 20f
            val elapsed = SystemClock.elapsedRealtime()

            // Top speed (only from decent fixes — a bad fix can report 200 km/h)
            if (accurate && speedKmh > topSpeedKmh) topSpeedKmh = speedKmh

            // Distance logic - filter GPS drift
            if (accurate && speedKmh > 3f) {
                lastLocation?.let { prev ->
                    val dist = prev.distanceTo(location)
                    if (dist > 1f) totalDistanceM += dist
                }
                lastLocation = location
            } else if (speedKmh > 3f) {
                lastLocation = location
            }

            val now = System.currentTimeMillis()
            val currentDuration = now - sessionStartTime - totalPausedTimeMs

            // Stop detection — minimum duration + hysteresis
            if (speedKmh < STOP_ENTRY_KMH) {
                if (!isStopped) {
                    if (stopCandidateStart == 0L) stopCandidateStart = now
                    if (now - stopCandidateStart >= STOP_MIN_MS) {
                        isStopped = true
                        lastStopStart = stopCandidateStart
                        stopsCount++
                        stopCandidateStart = 0L
                    }
                }
            } else if (speedKmh > STOP_EXIT_KMH) {
                stopCandidateStart = 0L
                if (isStopped && lastStopStart > 0L) {
                    stoppedTimeMs += (now - lastStopStart)
                    lastStopStart = 0L
                }
                isStopped = false
            }

            val gPeak: Float
            val events: Set<DrivingEventDetector.Event>
            val snapshot: DrivingEventDetector
            synchronized(detectorLock) {
                detector.onSpeed(elapsed, speedKmh / 3.6f, reliable = accurate || location.hasSpeedAccuracy())
                gPeak = detector.consumeGSinceFix()
                events = detector.consumeEvents()
                snapshot = detector
            }

            val point = DriveDataPoint(
                sessionId = 0, // Will be replaced on flush with real ID
                timestamp = now,
                speedKmh = speedKmh,
                linAccel = gPeak * SensorManager.GRAVITY_EARTH,
                // Peak horizontal G since the previous fix (not one random instantaneous sample)
                gForce = gPeak,
                latitude = location.latitude,
                longitude = location.longitude,
                altitude = location.altitude,
                isHardBrake = DrivingEventDetector.Event.HARD_BRAKE in events,
                isSharpTurn = DrivingEventDetector.Event.SHARP_TURN in events,
                isHardAccel = DrivingEventDetector.Event.HARD_ACCEL in events
            )

            if (recentPoints.size >= CHART_BUFFER_SIZE) recentPoints.removeFirst()
            recentPoints.addLast(point)

            // Batch flush to DB — streams ALL points to disk, no eviction
            pendingFlush.add(point)
            if (pendingFlush.size >= FLUSH_BATCH_SIZE) {
                val toFlush = pendingFlush.toList()
                pendingFlush.clear()
                val deferred = sessionIdDeferred
                serviceScope.launch {
                    val sessionId = deferred?.await() ?: return@launch
                    repository.saveDataPoints(toFlush.map { it.copy(sessionId = sessionId) })
                }
            }

            // 0-100 tracking
            if (speedKmh < 2f) {
                was0 = true
                accelStartTime = now
            } else if (was0 && speedKmh >= 100f) {
                val t = now - accelStartTime
                if (best0to100Ms == 0L || t < best0to100Ms) best0to100Ms = t
                was0 = false
            }

            _liveData.value = LiveDriveData(
                speedKmh = speedKmh,
                distanceKm = totalDistanceM / 1000f,
                durationMs = currentDuration,
                stoppedTimeMs = stoppedTimeMs,
                stopsCount = stopsCount,
                leftTurns = snapshot.leftTurns,
                rightTurns = snapshot.rightTurns,
                brakeEvents = snapshot.hardBrakes,
                sharpTurns = snapshot.sharpTurns,
                hardAccels = snapshot.hardAccels,
                maxAccelMs2 = snapshot.maxAccelMs2,
                maxDecelMs2 = snapshot.maxDecelMs2,
                peakGForce = snapshot.peakG,
                topCornerSpeedKmh = snapshot.topCornerSpeedKmh,
                safetyScore = calculateSafetyScore(snapshot),
                isTracking = true,
                speedHistory = recentPoints.map { it.speedKmh },
                gForceHistory = recentPoints.map { it.gForce }
            )

            updateNotification(speedKmh, totalDistanceM / 1000f)
        }
    }

    // ---------------------------------------------------------------- sensors

    override fun onSensorChanged(event: SensorEvent) {
        if (_isPaused.value) return
        val t = event.timestamp / 1_000_000L  // ns since boot → ms, same clock as elapsedRealtime
        val v = event.values
        synchronized(detectorLock) {
            when (event.sensor.type) {
                Sensor.TYPE_GRAVITY -> detector.onGravity(v[0], v[1], v[2])
                Sensor.TYPE_LINEAR_ACCELERATION -> detector.onLinearAccel(t, v[0], v[1], v[2])
                Sensor.TYPE_GYROSCOPE -> detector.onGyro(t, v[0], v[1], v[2])
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    private fun startLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        try {
            fusedLocationClient.requestLocationUpdates(request, locationCallback, locationHandlerThread.looper)
        } catch (e: SecurityException) {
            Log.w(TAG, "Location permission missing", e)
        }
    }

    private fun stopLocationUpdates() {
        fusedLocationClient.removeLocationUpdates(locationCallback)
    }

    private fun startSensorUpdates() {
        val handler = android.os.Handler(sensorHandlerThread.looper)
        for (type in intArrayOf(Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GYROSCOPE)) {
            sensorManager.getDefaultSensor(type)?.let {
                // 20 ms ≈ 50 Hz: plenty for vehicle dynamics, a fraction of SENSOR_DELAY_GAME's battery cost
                sensorManager.registerListener(this, it, 20_000, handler)
            }
        }
    }

    private fun stopSensorUpdates() {
        sensorManager.unregisterListener(this)
    }

    private fun calculateSafetyScore(d: DrivingEventDetector): Int {
        var score = 100
        score -= (d.hardBrakes * 5).coerceAtMost(25)
        score -= (d.sharpTurns * 4).coerceAtMost(20)
        score -= (d.hardAccels * 3).coerceAtMost(15)
        // Peak horizontal G (vertical bumps are excluded by the detector)
        score -= when {
            d.peakG > 0.8f -> 15
            d.peakG > 0.6f -> 8
            d.peakG > 0.45f -> 3
            else -> 0
        }
        return score.coerceIn(0, 100)
    }

    private fun generateTripName(): String {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return when {
            hour < 6  -> "Night Drive"
            hour < 12 -> "Morning Drive"
            hour < 17 -> "Afternoon Drive"
            hour < 21 -> "Evening Drive"
            else      -> "Night Drive"
        }
    }

    private fun resetSessionState() {
        totalDistanceM = 0f
        stoppedTimeMs = 0L
        stopsCount = 0
        topSpeedKmh = 0f
        best0to100Ms = 0L
        lastLocation = null
        was0 = false
        isStopped = true
        stopCandidateStart = 0L
        lastStopStart = 0L
        pauseStartTime = 0L
        totalPausedTimeMs = 0L
        autoStarted = false
        synchronized(detectorLock) { detector = DrivingEventDetector() }
        recentPoints.clear()
        pendingFlush.clear()
        sessionIdDeferred = null
        _liveData.value = LiveDriveData()
    }

    private fun buildNotification(speedKmh: Float, distanceKm: Float): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 21, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val paused = _isPaused.value
        val toggle = PendingIntent.getService(
            this, 22, intent(this, if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (paused) "DriveTracker — Paused" else "DriveTracker — Active")
            .setContentText("${speedKmh.toInt()} km/h  •  ${"%.1f".format(distanceKm)} km")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, if (paused) "Resume" else "Pause", toggle)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun updateNotification(speedKmh: Float, distanceKm: Float) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(speedKmh, distanceKm))
    }

    override fun onDestroy() {
        super.onDestroy()
        if (_isTracking.value) {
            // Destroyed without a stop command (system kill): keep what we have.
            stopTrackingAndSave()
        }
        serviceScope.cancel()
        stopLocationUpdates()
        stopSensorUpdates()
        locationHandlerThread.quitSafely()
        sensorHandlerThread.quitSafely()
    }

    companion object {
        private const val TAG = "DriveTrackingService"
        const val CHANNEL_ID = "drive_tracking_channel"
        const val PROMPT_CHANNEL_ID = "trip_prompts"
        const val NOTIFICATION_ID = 1001
        const val PROMPT_NOTIFICATION_ID = 1002

        const val ACTION_START = "com.drivetracker.action.START"
        const val ACTION_STOP = "com.drivetracker.action.STOP"
        const val ACTION_PAUSE = "com.drivetracker.action.PAUSE"
        const val ACTION_RESUME = "com.drivetracker.action.RESUME"
        const val ACTION_CAR_CONNECTED = "com.drivetracker.action.CAR_CONNECTED"
        const val ACTION_CAR_DISCONNECTED = "com.drivetracker.action.CAR_DISCONNECTED"
        const val ACTION_KEEP_TRACKING = "com.drivetracker.action.KEEP_TRACKING"
        const val EXTRA_AUTO = "auto"

        /** Survives service destruction so the final trip write is never cancelled. */
        private val persistScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        private val _liveData = MutableStateFlow(LiveDriveData())
        val liveData: StateFlow<LiveDriveData> = _liveData

        private val _isTracking = MutableStateFlow(false)
        val isTracking: StateFlow<Boolean> = _isTracking

        private val _isPaused = MutableStateFlow(false)
        val isPaused: StateFlow<Boolean> = _isPaused

        /** True while we are asking "Android Auto disconnected — stop trip?". */
        private val _stopPrompt = MutableStateFlow(false)
        val stopPrompt: StateFlow<Boolean> = _stopPrompt

        fun intent(context: Context, action: String) =
            Intent(context, DriveTrackingService::class.java).setAction(action)

        fun hasLocationPermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

        /** Commands that may need to bring the service up must use startForegroundService. */
        fun start(context: Context, auto: Boolean = false): Boolean {
            if (!hasLocationPermission(context)) return false
            ContextCompat.startForegroundService(context, intent(context, ACTION_START).putExtra(EXTRA_AUTO, auto))
            return true
        }

        fun stop(context: Context) = send(context, ACTION_STOP)
        fun pause(context: Context) = send(context, ACTION_PAUSE)
        fun resume(context: Context) = send(context, ACTION_RESUME)
        fun keepTracking(context: Context) = send(context, ACTION_KEEP_TRACKING)

        /** Only used while the service is already running (so plain startService is allowed). */
        private fun send(context: Context, action: String) {
            if (!_isTracking.value) {
                if (action == ACTION_KEEP_TRACKING) _stopPrompt.value = false
                return
            }
            context.startService(intent(context, action))
        }

        fun createNotificationChannels(context: Context) {
            val nm = context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Drive Tracking", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Active drive tracking" }
            )
            nm.createNotificationChannel(
                NotificationChannel(PROMPT_CHANNEL_ID, "Trip prompts", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Start/stop prompts when Android Auto connects or disconnects" }
            )
        }
    }
}
