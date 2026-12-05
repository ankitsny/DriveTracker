package com.drivetracker.tpms

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers which wheel each sensor MAC is mapped to. Local only (SharedPreferences) — the whole
 * point of this feature is to read the user's own sensors without any account or cloud.
 */
@Singleton
class TpmsStore @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences("tpms_wheels", Context.MODE_PRIVATE)
    private val cfg = context.getSharedPreferences("tpms_config", Context.MODE_PRIVATE)
    private val _mapping = MutableStateFlow(load())
    val mapping: StateFlow<Map<String, Wheel>> = _mapping

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<TpmsConfig> = _config

    private fun loadConfig() = TpmsConfig(
        targetPsi = cfg.getInt("target", 33),
        lowTolerancePsi = cfg.getInt("lowTol", 3),
        highTolerancePsi = cfg.getInt("highTol", 10),
        highAlertEnabled = cfg.getBoolean("highOn", true),
        mode = runCatching { AlertMode.valueOf(cfg.getString("mode", "ON")!!) }.getOrDefault(AlertMode.ON),
    )

    fun setConfig(c: TpmsConfig) {
        cfg.edit()
            .putInt("target", c.targetPsi)
            .putInt("lowTol", c.lowTolerancePsi)
            .putInt("highTol", c.highTolerancePsi)
            .putBoolean("highOn", c.highAlertEnabled)
            .putString("mode", c.mode.name)
            .apply()
        _config.value = c
    }

    private fun load(): Map<String, Wheel> = prefs.all.mapNotNull { (mac, v) ->
        (v as? String)?.let { name -> runCatching { mac to Wheel.valueOf(name) }.getOrNull() }
    }.toMap()

    /** Assign a sensor to a wheel. Exclusive: any other sensor already on that wheel is freed. */
    fun assign(mac: String, wheel: Wheel) {
        val e = prefs.edit()
        if (wheel == Wheel.OTHER) {
            e.remove(mac)
        } else {
            _mapping.value.filter { it.value == wheel }.keys.forEach { e.remove(it) }
            e.putString(mac, wheel.name)
        }
        e.apply()
        _mapping.value = load()
    }

    fun wheelOf(mac: String): Wheel = _mapping.value[mac] ?: Wheel.OTHER
}
