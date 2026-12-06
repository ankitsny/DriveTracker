package com.drivetracker.tpms

import android.content.Context
import com.drivetracker.data.local.WheelAssignmentDao
import com.drivetracker.data.model.WheelAssignment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers which wheel each sensor MAC is mapped to. Stored in Room (same DB as the trips) so it
 * survives app updates — SharedPreferences did not, in practice. Alert config stays in prefs.
 * Local only: no account, no cloud; reading the user's own sensors.
 */
@Singleton
class TpmsStore @Inject constructor(
    @ApplicationContext context: Context,
    private val dao: WheelAssignmentDao,
) {

    private val cfg = context.getSharedPreferences("tpms_config", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("tpms_wheels", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _mapping = MutableStateFlow<Map<String, Wheel>>(emptyMap())
    val mapping: StateFlow<Map<String, Wheel>> = _mapping

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<TpmsConfig> = _config

    init {
        scope.launch {
            migrateLegacyPrefs()
            _mapping.value = loadFromDb()
        }
    }

    private suspend fun loadFromDb(): Map<String, Wheel> = dao.getAll().mapNotNull { a ->
        runCatching { a.mac to Wheel.valueOf(a.wheel) }.getOrNull()
    }.toMap()

    /** Carry assignments from the old SharedPreferences store into Room once, then clear the prefs. */
    private suspend fun migrateLegacyPrefs() {
        val old = legacy.all
        if (old.isEmpty()) return
        old.forEach { (mac, v) ->
            val name = v as? String ?: return@forEach
            runCatching { Wheel.valueOf(name) }.getOrNull()?.let { dao.upsert(WheelAssignment(mac, it.name)) }
        }
        legacy.edit().clear().apply()
    }

    private fun loadConfig() = TpmsConfig(
        targetPsi = cfg.getInt("target", 33),
        lowTolerancePsi = cfg.getInt("lowTol", 3),
        highTolerancePsi = cfg.getInt("highTol", 10),
        highAlertEnabled = cfg.getBoolean("highOn", true),
        mode = runCatching { AlertMode.valueOf(cfg.getString("mode", "ON")!!) }.getOrDefault(AlertMode.ON),
        scanPowerCharging = runCatching { ScanPower.valueOf(cfg.getString("scanChg", "REALTIME")!!) }.getOrDefault(ScanPower.REALTIME),
        scanPowerBattery = runCatching { ScanPower.valueOf(cfg.getString("scanBat", "BALANCED")!!) }.getOrDefault(ScanPower.BALANCED),
    )

    fun setConfig(c: TpmsConfig) {
        cfg.edit()
            .putInt("target", c.targetPsi)
            .putInt("lowTol", c.lowTolerancePsi)
            .putInt("highTol", c.highTolerancePsi)
            .putBoolean("highOn", c.highAlertEnabled)
            .putString("mode", c.mode.name)
            .putString("scanChg", c.scanPowerCharging.name)
            .putString("scanBat", c.scanPowerBattery.name)
            .apply()
        _config.value = c
    }

    /** Assign a sensor to a wheel. Exclusive: any other sensor already on that wheel is freed. */
    fun assign(mac: String, wheel: Wheel) {
        // Update the in-memory cache first so the BLE hot path and UI react immediately.
        _mapping.value = if (wheel == Wheel.OTHER) {
            _mapping.value - mac
        } else {
            _mapping.value.filterValues { it != wheel } + (mac to wheel)
        }
        scope.launch {
            if (wheel == Wheel.OTHER) {
                dao.delete(mac)
            } else {
                dao.deleteByWheel(wheel.name)
                dao.upsert(WheelAssignment(mac, wheel.name))
            }
        }
    }

    fun wheelOf(mac: String): Wheel = _mapping.value[mac] ?: Wheel.OTHER
}
