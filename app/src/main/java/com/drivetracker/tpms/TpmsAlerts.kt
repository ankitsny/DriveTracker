package com.drivetracker.tpms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.drivetracker.R
import com.drivetracker.auto.CarConnectionMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Watches assigned tyre sensors and raises a notification when a wheel leaves the target band.
 * Deliberately quiet, and per-wheel:
 *  - one notification per wheel (id [NOTIF_BASE] + wheel.ordinal), never clubbed;
 *  - fires once on the in->out crossing, silent until the wheel recovers (hysteresis);
 *  - never repeats a wheel more often than [MIN_REPEAT_MS];
 *  - each alert carries "Snooze 1h" and "Till next drive" actions that mute only that wheel;
 *  - respects [AlertMode]: OFF mutes all; OFF_UNTIL_AA mutes until Android Auto next connects.
 * Only sensors mapped to a wheel are considered, so other cars' sensors never alert.
 */
@Singleton
class TpmsAlerts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: TpmsScanner,
    private val store: TpmsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val wasOut = HashMap<String, Boolean>()
    private val lastNotifyMs = HashMap<String, Long>()
    private val snoozeUntilMs = HashMap<String, Long>()
    private val snoozeTillDrive = HashSet<String>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        createChannel()
        scope.launch {
            CarConnectionMonitor.connected.collect { connected ->
                if (connected) {
                    snoozeTillDrive.clear()                 // new drive: clear per-wheel "till next drive"
                    if (store.config.value.mode == AlertMode.OFF_UNTIL_AA) {
                        store.setConfig(store.config.value.copy(mode = AlertMode.ON))
                    }
                }
            }
        }
        scope.launch {
            combine(scanner.sensors, store.config) { sensors, cfg -> sensors to cfg }
                .collect { (sensors, cfg) -> evaluate(sensors, cfg) }
        }
    }

    /** From the notification actions. Mutes just this sensor. */
    fun snooze(mac: String, kind: String) {
        when (kind) {
            SNOOZE_1H -> snoozeUntilMs[mac] = System.currentTimeMillis() + 60 * 60 * 1000L
            SNOOZE_DRIVE -> snoozeTillDrive += mac
        }
        store.wheelOf(mac).let { w ->
            if (w != Wheel.OTHER) NotificationManagerCompat.from(context).cancel(NOTIF_BASE + w.ordinal)
        }
    }

    private fun muted(mac: String): Boolean =
        mac in snoozeTillDrive || System.currentTimeMillis() < (snoozeUntilMs[mac] ?: 0L)

    private fun evaluate(sensors: List<TpmsSensor>, cfg: TpmsConfig) {
        for (s in sensors.filter { it.wheel != Wheel.OTHER }) {
            val out = cfg.outOfBand(s.reading.pressurePsi)
            val prev = wasOut[s.mac] ?: false
            wasOut[s.mac] = out
            if (!out || prev) continue
            if (cfg.mode != AlertMode.ON || muted(s.mac)) continue
            val now = System.currentTimeMillis()
            if (now - (lastNotifyMs[s.mac] ?: 0L) < MIN_REPEAT_MS) continue
            lastNotifyMs[s.mac] = now
            notify(s, cfg)
        }
    }

    private fun notify(s: TpmsSensor, cfg: TpmsConfig) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val dir = if (cfg.tooLow(s.reading.pressurePsi)) "LOW" else "HIGH"
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_car_tyre)
            .setContentTitle("${s.wheel.label}: $dir pressure")
            .setContentText("${s.reading.pressurePsi} PSI (ok ${cfg.low()}–${if (cfg.highAlertEnabled) cfg.high().toString() else "∞"})")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "Snooze 1h", snoozeIntent(s.mac, SNOOZE_1H))
            .addAction(0, "Till next drive", snoozeIntent(s.mac, SNOOZE_DRIVE))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIF_BASE + s.wheel.ordinal, n)
        } catch (_: SecurityException) { /* POST_NOTIFICATIONS not granted */ }
    }

    private fun snoozeIntent(mac: String, kind: String): PendingIntent {
        val i = Intent(context, TpmsSnoozeReceiver::class.java)
            .setAction("$ACTION_SNOOZE.$kind.$mac")   // unique action -> distinct PendingIntent
            .putExtra("mac", mac).putExtra("kind", kind)
        return PendingIntent.getBroadcast(context, 0, i, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun createChannel() {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Tyre pressure alerts", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Warns when a tyre leaves the target pressure band" }
        )
    }

    companion object {
        const val SNOOZE_1H = "1h"
        const val SNOOZE_DRIVE = "drive"
        const val ACTION_SNOOZE = "com.drivetracker.tpms.SNOOZE"
        private const val CHANNEL_ID = "tpms_alerts"
        private const val NOTIF_BASE = 2100
        private const val MIN_REPEAT_MS = 15 * 60 * 1000L
    }
}
