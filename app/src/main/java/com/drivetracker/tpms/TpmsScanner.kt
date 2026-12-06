package com.drivetracker.tpms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import com.drivetracker.auto.CarConnectionMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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

    /** User pressed "Scan" on the phone screen (off-car). Android Auto drives auto-scan separately. */
    private val manual = MutableStateFlow(false)

    /** Scan runs automatically while Android Auto is connected, or while the user holds a manual scan. */
    val active: StateFlow<Boolean> =
        combine(CarConnectionMonitor.connected, manual) { car, m -> car || m }
            .stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launch { active.collect { on -> if (on) startScanning() else stopScanning() } }
    }

    /** Off-car manual control from the TPMS screen. No effect on the Android Auto auto-scan. */
    fun setManualScan(on: Boolean) { manual.value = on }

    /** Sensors seen this scan, assigned wheels first, with the user's wheel labels applied. */
    val sensors: StateFlow<List<TpmsSensor>> =
        combine(readings, store.mapping) { seen, mapping ->
            seen.values
                .map { it.copy(wheel = mapping[it.mac] ?: Wheel.OTHER) }
                .sortedWith(compareBy({ it.wheel.ordinal }, { it.mac }))
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private var scanner: BluetoothLeScanner? = null
    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = ingest(result)

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach(::ingest)
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed: $errorCode")
        }
    }

    private fun ingest(result: ScanResult) {
        val raw = result.scanRecord?.bytes ?: return
        val reading = TpmsParser.parse(result.device.address, raw) ?: return
        // Ground-truth log: decoded value next to the raw advertisement, so a reading that disagrees
        // with the vendor app can be checked against the bytes that produced it (no guessing scale).
        Log.d(TAG, "tpms ${reading.mac} p=${reading.pressurePsi} t=${reading.tempC} " +
            "enc=${reading.encrypted} rssi=${result.rssi} adv=${raw.toHex()}")
        readings.value = readings.value + (reading.mac to TpmsSensor(
            mac = reading.mac,
            wheel = store.wheelOf(reading.mac),
            reading = reading,
            rssi = result.rssi,
            lastSeenMs = System.currentTimeMillis(),
        ))
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** Debug only: inject synthetic sensors so the UI can be seen without live (awake) hardware. */
    fun injectDemo() {
        val now = System.currentTimeMillis()
        val demo = listOf(
            Wheel.FRONT_LEFT to Triple(32, 28, 95),
            Wheel.FRONT_RIGHT to Triple(33, 29, 92),
            Wheel.REAR_LEFT to Triple(23, 31, 88),   // under-inflated, shows red
            Wheel.REAR_RIGHT to Triple(30, 30, 90),
        ).mapIndexed { i, (w, v) ->
            val mac = "C0:FF:EE:00:00:0${i + 1}"
            store.assign(mac, w)
            mac to TpmsSensor(mac, w, TpmsReading(mac, v.first, v.second, v.third, encrypted = true), rssi = -60 - i, lastSeenMs = now)
        }
        readings.value = readings.value + demo
    }

    @SuppressLint("MissingPermission") // caller guarantees BLUETOOTH_SCAN / location is granted
    private fun startScanning() {
        if (scanner != null) return
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            Log.w(TAG, "Bluetooth off or unavailable")
            return
        }
        val s = adapter.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            // OnePlus/Oppo ColorOS filters repeated/weak adverts hard without these, so readings
            // freeze on the first frame. Aggressive match + max matches keeps them flowing live.
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0)
            .build()
        try {
            s.startScan(emptyList(), settings, callback)
            scanner = s
        } catch (e: Exception) {
            Log.w(TAG, "startScan: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanning() {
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
