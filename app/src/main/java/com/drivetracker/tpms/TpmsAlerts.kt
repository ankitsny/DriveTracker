package com.drivetracker.tpms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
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
 * Watches assigned tyre sensors and raises a notification when a wheel's pressure leaves the
 * target band. Deliberately quiet:
 *  - fires once when a wheel crosses out of band, then stays silent until it recovers (hysteresis);
 *  - never repeats for the same wheel more often than [MIN_REPEAT_MS];
 *  - respects [AlertMode]: OFF silences everything; OFF_UNTIL_AA silences until Android Auto next
 *    connects, then re-arms itself (so "off for this stop" becomes on again next drive).
 * Only sensors the user has mapped to a wheel are considered, so other cars' sensors never alert.
 */
@Singleton
class TpmsAlerts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: TpmsScanner,
    private val store: TpmsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Per-MAC: was it out of band at the last reading, and when did we last notify. */
    private val wasOut = HashMap<String, Boolean>()
    private val lastNotifyMs = HashMap<String, Long>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        createChannel()

        // Re-arm OFF_UNTIL_AA when Android Auto connects (rising edge false -> true).
        scope.launch {
            CarConnectionMonitor.connected.collect { connected ->
                if (connected && store.config.value.mode == AlertMode.OFF_UNTIL_AA) {
                    store.setConfig(store.config.value.copy(mode = AlertMode.ON))
                }
            }
        }

        scope.launch {
            combine(scanner.sensors, store.config) { sensors, cfg -> sensors to cfg }
                .collect { (sensors, cfg) -> evaluate(sensors, cfg) }
        }
    }

    private fun evaluate(sensors: List<TpmsSensor>, cfg: TpmsConfig) {
        val assigned = sensors.filter { it.wheel != Wheel.OTHER }
        for (s in assigned) {
            val out = cfg.outOfBand(s.reading.pressurePsi)
            val prev = wasOut[s.mac] ?: false
            wasOut[s.mac] = out
            if (!out || prev) continue                 // only on the in->out transition
            if (cfg.mode != AlertMode.ON) continue      // OFF / OFF_UNTIL_AA: track, don't notify
            val now = System.currentTimeMillis()
            if (now - (lastNotifyMs[s.mac] ?: 0L) < MIN_REPEAT_MS) continue
            lastNotifyMs[s.mac] = now
            notify(s, cfg)
        }
    }

    private fun notify(s: TpmsSensor, cfg: TpmsConfig) {
        if (NotificationManagerCompat.from(context).areNotificationsEnabled().not()) return
        val dir = if (s.reading.pressurePsi < cfg.low()) "LOW" else "HIGH"
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_car_tyre)
            .setContentTitle("${s.wheel.label}: $dir pressure")
            .setContentText("${s.reading.pressurePsi} PSI (target ${cfg.targetPsi}±${cfg.tolerancePsi})")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIF_BASE + s.wheel.ordinal, n)
        } catch (_: SecurityException) { /* POST_NOTIFICATIONS not granted */ }
    }

    private fun createChannel() {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Tyre pressure alerts", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Warns when a tyre leaves the target pressure band" }
        )
    }

    private companion object {
        const val CHANNEL_ID = "tpms_alerts"
        const val NOTIF_BASE = 2100
        const val MIN_REPEAT_MS = 15 * 60 * 1000L
    }
}
