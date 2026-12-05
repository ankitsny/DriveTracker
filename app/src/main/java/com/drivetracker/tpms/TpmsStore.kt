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
    private val _mapping = MutableStateFlow(load())
    val mapping: StateFlow<Map<String, Wheel>> = _mapping

    private fun load(): Map<String, Wheel> = prefs.all.mapNotNull { (mac, v) ->
        (v as? String)?.let { name -> runCatching { mac to Wheel.valueOf(name) }.getOrNull() }
    }.toMap()

    fun assign(mac: String, wheel: Wheel) {
        if (wheel == Wheel.OTHER) prefs.edit().remove(mac).apply()
        else prefs.edit().putString(mac, wheel.name).apply()
        _mapping.value = load()
    }

    fun wheelOf(mac: String): Wheel = _mapping.value[mac] ?: Wheel.OTHER
}
