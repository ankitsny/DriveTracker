package com.drivetracker.tpms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.drivetracker.auto.CarConnectionMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
    private var manualTimeout: Job? = null

    /** Whether the phone is on external power now. Updated by [powerReceiver]. */
    private val charging = MutableStateFlow(readCharging())
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { charging.value = readCharging() }
    }

    /** What scan to run now: on/off plus the power level the user picked for this context. */
    private data class ScanPlan(val on: Boolean, val power: ScanPower)

    /**
     * Scan runs while Android Auto is connected, or while a manual scan is held. The power level is
     * the user's charging setting when on external power (wired AA / plugged in) and the battery
     * setting otherwise (wireless AA, off-car manual). Changes here restart the scan with the new mode.
     */
    private val plan: StateFlow<ScanPlan> =
        combine(CarConnectionMonitor.connected, manual, charging, store.config) { car, m, chg, cfg ->
            val power = if (chg) cfg.scanPowerCharging else cfg.scanPowerBattery
            when {
                car -> ScanPlan(true, power)
                m -> ScanPlan(true, cfg.scanPowerBattery)   // manual is always off-car → battery setting
                else -> ScanPlan(false, power)
            }
        }.stateIn(scope, SharingStarted.Eagerly, ScanPlan(false, ScanPower.BALANCED))

    /** True while scanning — drives the UI's scanning indicator. */
    val active: StateFlow<Boolean> =
        plan.map { it.on }.stateIn(scope, SharingStarted.Eagerly, false)

    init {
        context.registerReceiver(powerReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        })
        scope.launch {
            plan.collect { p ->                             // data class: emits only when on/power changes
                stopScanning()                              // restart so the power level follows the plan
                if (p.on) startScanning(p.power)
            }
        }
    }

    private fun readCharging(): Boolean {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return when (i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
            else -> false
        }
    }

    /** Off-car manual control from the TPMS screen. Auto-stops after a few minutes so the radio never
     *  runs flat-out on battery if the user walks away with the screen open. */
    fun setManualScan(on: Boolean) {
        manual.value = on
        manualTimeout?.cancel()
        if (on) manualTimeout = scope.launch { delay(MANUAL_SCAN_TIMEOUT_MS); manual.value = false }
    }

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
    private fun startScanning(power: ScanPower) {
        if (scanner != null) return
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            Log.w(TAG, "Bluetooth off or unavailable")
            return
        }
        val s = adapter.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(
                when (power) {
                    ScanPower.REALTIME -> ScanSettings.SCAN_MODE_LOW_LATENCY
                    ScanPower.BALANCED -> ScanSettings.SCAN_MODE_BALANCED
                    ScanPower.SAVER -> ScanSettings.SCAN_MODE_LOW_POWER
                }
            )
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
        const val MANUAL_SCAN_TIMEOUT_MS = 3 * 60 * 1000L
    }
}
