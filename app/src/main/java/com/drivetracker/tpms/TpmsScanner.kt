package com.drivetracker.tpms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Scans for Treel/Smart-Tyre TPMS sensors and exposes their latest readings. Low-latency scan with
 * no hardware filter (the app scans unfiltered too); [TpmsParser] decides which adverts are ours.
 *
 * Scanning runs only while [start] is active (screen visible) to spare the battery.
 */
@Singleton
class TpmsScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: TpmsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val readings = MutableStateFlow<Map<String, TpmsSensor>>(emptyMap())

    /** Sensors seen this scan, assigned wheels first, with the user's wheel labels applied. */
    val sensors: StateFlow<List<TpmsSensor>> =
        combine(readings, store.mapping) { seen, mapping ->
            seen.values
                .map { it.copy(wheel = mapping[it.mac] ?: Wheel.OTHER) }
                .sortedWith(compareBy({ it.wheel.ordinal }, { it.mac }))
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private var scanner: BluetoothLeScanner? = null
    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val raw = result.scanRecord?.bytes ?: return
            val reading = TpmsParser.parse(result.device.address, raw) ?: return
            readings.value = readings.value + (reading.mac to TpmsSensor(
                mac = reading.mac,
                wheel = store.wheelOf(reading.mac),
                reading = reading,
                rssi = result.rssi,
                lastSeenMs = System.currentTimeMillis(),
            ))
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed: $errorCode")
        }
    }

    @SuppressLint("MissingPermission") // caller guarantees BLUETOOTH_SCAN / location is granted
    fun start() {
        if (scanner != null) return
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            Log.w(TAG, "Bluetooth off or unavailable")
            return
        }
        val s = adapter.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            s.startScan(emptyList(), settings, callback)
            scanner = s
        } catch (e: Exception) {
            Log.w(TAG, "startScan: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        try {
            scanner?.stopScan(callback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan: ${e.message}")
        }
        scanner = null
    }

    private companion object {
        const val TAG = "TpmsScanner"
    }
}
