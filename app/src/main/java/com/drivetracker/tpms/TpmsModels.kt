package com.drivetracker.tpms

/**
 * One decoded Treel/Smart-Tyre TPMS advertisement.
 *
 * Decoding is reverse-engineered from the Smart Tyre app so DriveTracker can read the user's own
 * sensors directly over BLE, with no account, login or cloud call. Sensor identity is the BLE MAC.
 *
 * @property pressurePsi tyre pressure in PSI (the unit the sensors broadcast in)
 * @property tempC surface temperature in °C
 * @property batteryPct battery 0..100, or null when the advertisement does not carry it (legacy)
 */
data class TpmsReading(
    val mac: String,
    val pressurePsi: Int,
    val tempC: Int,
    val batteryPct: Int?,
    val encrypted: Boolean,
)

/** Wheel position a sensor is mapped to. OTHER = seen but not yet assigned. */
enum class Wheel(val label: String, val code: String) {
    FRONT_LEFT("Front left", "FL"),
    FRONT_RIGHT("Front right", "FR"),
    REAR_LEFT("Rear left", "RL"),
    REAR_RIGHT("Rear right", "RR"),
    SPARE("Spare / stepney", "SP"),
    OTHER("Unassigned", "–"),
    ;
    /** The four road wheels (used by the car diagram); SPARE and OTHER are listed separately. */
    companion object { val ROAD = listOf(FRONT_LEFT, FRONT_RIGHT, REAR_LEFT, REAR_RIGHT) }
}

/** Pressure-alert behaviour. */
enum class AlertMode { ON, OFF, OFF_UNTIL_AA }

/** BLE scan power. Higher = fresher readings, more battery. Maps to an Android SCAN_MODE_*. */
enum class ScanPower(val label: String) {
    REALTIME("Real-time"),   // SCAN_MODE_LOW_LATENCY, continuous
    BALANCED("Balanced"),    // SCAN_MODE_BALANCED, ~40% duty
    SAVER("Battery saver"),  // SCAN_MODE_LOW_POWER, ~10% duty
}

/**
 * Target pressure and alert settings. One target for all wheels (spare included); alerts fire when
 * a wheel is more than [tolerancePsi] away from [targetPsi].
 */
data class TpmsConfig(
    val targetPsi: Int = 33,
    /** Low alert at targetPsi - lowTolerancePsi. Kept tight: underinflation is the dangerous case. */
    val lowTolerancePsi: Int = 3,
    /** High alert at targetPsi + highTolerancePsi. Wide by default so normal hot-tyre rise
     *  (Indian summer highway runs, +5..+8 PSI) does not nag. */
    val highTolerancePsi: Int = 10,
    /** Turn the high-pressure warning off entirely -> low-pressure-only alerts. */
    val highAlertEnabled: Boolean = true,
    val mode: AlertMode = AlertMode.ON,
    /** Scan power while charging or on Android Auto (car power available). */
    val scanPowerCharging: ScanPower = ScanPower.REALTIME,
    /** Scan power on battery — covers wireless Android Auto and off-car manual scans. */
    val scanPowerBattery: ScanPower = ScanPower.BALANCED,
) {
    fun low() = targetPsi - lowTolerancePsi
    fun high() = targetPsi + highTolerancePsi
    fun tooLow(psi: Int) = psi < low()
    fun tooHigh(psi: Int) = highAlertEnabled && psi > high()
    fun outOfBand(psi: Int) = tooLow(psi) || tooHigh(psi)
}

/** A sensor as currently seen in a scan: its latest reading plus signal/freshness. */
data class TpmsSensor(
    val mac: String,
    val wheel: Wheel,
    val reading: TpmsReading,
    val rssi: Int,
    val lastSeenMs: Long,
)
