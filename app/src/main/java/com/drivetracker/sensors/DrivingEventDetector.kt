package com.drivetracker.sensors

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Orientation-independent detection of driving events (hard brake, hard acceleration,
 * sharp turn) and turn counting.
 *
 * Why this exists — the previous detector had three problems that made it far too sensitive:
 *  1. It used the phone's raw Z-gyro axis as "yaw". That's only true when the phone lies flat;
 *     in a dash mount, or when the phone is picked up, any rotation fired a "sharp turn".
 *  2. Any gyro rate above 0.8 rad/s was a *sharp* turn, so every ordinary corner was flagged.
 *  3. Hard brakes used the 3-D accelerometer magnitude (including vertical) — potholes,
 *     speed bumps and door slams counted as braking if GPS speed had dipped at all.
 *
 * Approach:
 *  - Project gyro onto the gravity vector → true yaw rate, whatever the phone orientation.
 *  - Lateral acceleration = speed × yaw rate (physics, no orientation calibration needed).
 *  - Remove the vertical component from linear acceleration → horizontal acceleration.
 *  - Hard brake / acceleration must be confirmed by BOTH the accelerometer and the GPS
 *    speed trend, sustained, above a minimum speed.
 *  - Rotation around non-vertical axes means the phone is being handled → suppress events.
 *
 * All timestamps are milliseconds on the same monotonic clock (elapsedRealtime).
 * Not thread-safe: feed it from a single thread.
 */
class DrivingEventDetector(private val cfg: Config = Config()) {

    data class Config(
        // Thresholds (m/s²).  0.1 g ≈ 0.98 m/s².  Typical telematics "harsh" levels are 0.3–0.45 g.
        val hardBrakeSensorMs2: Float = 3.4f,     // ≈ 0.35 g horizontal, sustained
        val hardBrakeGpsMs2: Float = 2.7f,        // GPS speed drop rate (GPS smooths peaks)
        val hardAccelSensorMs2: Float = 3.0f,     // ≈ 0.31 g
        val hardAccelGpsMs2: Float = 2.5f,
        val sharpTurnLatMs2: Float = 3.9f,        // ≈ 0.40 g lateral
        val sustainMs: Long = 400L,               // how long a level must hold to count
        val sharpTurnSustainMs: Long = 600L,
        val minBrakeSpeedKmh: Float = 15f,        // brakes below this are parking manoeuvres
        val minAccelEndSpeedKmh: Float = 10f,
        val minSharpTurnSpeedKmh: Float = 20f,
        val minTurnSpeedKmh: Float = 8f,
        val eventCooldownMs: Long = 5_000L,
        // Turn counting
        val turnStartYawRad: Float = 0.12f,       // ≈ 7°/s
        val turnEndYawRad: Float = 0.06f,
        val turnEndHoldMs: Long = 1_000L,
        val turnMinAngleDeg: Float = 50f,         // lane changes / gentle bends are not "turns"
        // Phone-handling rejection: rotation about non-vertical axes (rad/s)
        val handlingRateRad: Float = 1.0f,
        val handlingHoldMs: Long = 1_500L,
        // Smoothing time constants
        val accelTauMs: Float = 350f,
        val yawTauMs: Float = 300f,
        // GPS speed trend window
        val gpsWindowMs: Long = 2_000L
    )

    enum class Event { HARD_BRAKE, HARD_ACCEL, SHARP_TURN }

    // ---- Public results -------------------------------------------------------------------
    var hardBrakes = 0; private set
    var hardAccels = 0; private set
    var sharpTurns = 0; private set
    var leftTurns = 0; private set
    var rightTurns = 0; private set
    var maxAccelMs2 = 0f; private set
    var maxDecelMs2 = 0f; private set
    var peakG = 0f; private set
    var topCornerSpeedKmh = 0f; private set
    /** Yaw rate in rad/s, positive = turning left. Exposed for debugging/UI. */
    var yawRate = 0f; private set

    // ---- Orientation ----------------------------------------------------------------------
    private var gx = 0f; private var gy = 0f; private var gz = 1f   // unit "up" vector in phone frame
    private var hasGravity = false

    // ---- Smoothed signals -----------------------------------------------------------------
    private var ahx = 0f; private var ahy = 0f; private var ahz = 0f  // horizontal accel (EMA)
    private var lastAccelT = -1L
    private var yawS = 0f
    private var offAxisS = 0f
    private var lastGyroT = -1L
    private var horizMag = 0f

    // ---- Speed ----------------------------------------------------------------------------
    private var speedMs = 0f
    private val speedHist = ArrayDeque<Pair<Long, Float>>()   // (t, m/s)
    var hasAccelSensor = false; private set

    // ---- Sustain tracking -----------------------------------------------------------------
    private var longAboveSince = -1L
    private var latAboveSince = -1L
    /** Highest sustained longitudinal accel since the last GPS evaluation (m/s²). */
    private var sustainedLongPeak = 0f
    private var sustainedLongPeakT = -1L
    private var handlingUntil = -1L

    // ---- Turn episode ---------------------------------------------------------------------
    private var inTurn = false
    private var turnAngle = 0f
    private var turnQuietSince = -1L
    private var turnMaxSpeedKmh = 0f
    private var sharpFiredThisTurn = false

    private var lastBrakeT = Long.MIN_VALUE / 2
    private var lastAccelEvtT = Long.MIN_VALUE / 2
    private var lastSharpT = Long.MIN_VALUE / 2

    // ---- Per-GPS-fix outputs (consumed by the caller when it writes a data point) --------
    private var gSinceFix = 0f
    private val pending = mutableSetOf<Event>()

    fun onGravity(x: Float, y: Float, z: Float) {
        val n = sqrt(x * x + y * y + z * z)
        if (n < 1f) return
        gx = x / n; gy = y / n; gz = z / n
        hasGravity = true
    }

    fun onLinearAccel(tMs: Long, x: Float, y: Float, z: Float) {
        hasAccelSensor = true
        // Remove vertical component → horizontal plane of the car.
        val up = x * gx + y * gy + z * gz
        val hx = x - up * gx; val hy = y - up * gy; val hz = z - up * gz

        val dt = if (lastAccelT < 0) 0L else (tMs - lastAccelT).coerceIn(0L, 500L)
        lastAccelT = tMs
        val a = alpha(dt, cfg.accelTauMs)
        ahx += a * (hx - ahx); ahy += a * (hy - ahy); ahz += a * (hz - ahz)
        horizMag = sqrt(ahx * ahx + ahy * ahy + ahz * ahz)

        if (handling(tMs)) {
            longAboveSince = -1L
            return
        }

        val g = horizMag / GRAVITY
        if (g > gSinceFix) gSinceFix = g
        if (g > peakG) peakG = g

        // Longitudinal ≈ horizontal minus the lateral part explained by the turn.
        val lat = latAccel()
        val lon = sqrt(max(0f, horizMag * horizMag - lat * lat))

        // Track the peak of any *sustained* longitudinal excursion; brief spikes (bumps,
        // door slams) never last long enough to register.
        val minLevel = minOf(cfg.hardAccelSensorMs2, cfg.hardBrakeSensorMs2)
        longAboveSince = trackSustain(lon >= minLevel, longAboveSince, tMs)
        val sustainedFor = if (longAboveSince >= 0) tMs - longAboveSince else 0L
        if (tMs - sustainedLongPeakT > 3_000L) sustainedLongPeak = 0f
        if (sustainedFor >= cfg.sustainMs && lon > sustainedLongPeak) {
            sustainedLongPeak = lon
            sustainedLongPeakT = tMs
        }
    }

    fun onGyro(tMs: Long, x: Float, y: Float, z: Float) {
        val yaw = x * gx + y * gy + z * gz                      // + = CCW from above = left
        val ox = x - yaw * gx; val oy = y - yaw * gy; val oz = z - yaw * gz
        val offAxis = sqrt(ox * ox + oy * oy + oz * oz)

        val dt = if (lastGyroT < 0) 0L else (tMs - lastGyroT).coerceIn(0L, 500L)
        lastGyroT = tMs
        val a = alpha(dt, cfg.yawTauMs)
        yawS += a * (yaw - yawS)
        offAxisS += a * (offAxis - offAxisS)
        yawRate = yawS

        if (hasGravity && offAxisS > cfg.handlingRateRad) {
            handlingUntil = tMs + cfg.handlingHoldMs
            // A phone being picked up mid-turn invalidates the episode.
            inTurn = false; turnAngle = 0f; latAboveSince = -1L
            return
        }
        if (handling(tMs)) return

        updateTurn(tMs, dt)
        updateSharpTurn(tMs)
    }

    /**
     * Feed a GPS fix. [reliable] should be false when accuracy is poor; the fix still updates
     * speed but won't be used to confirm events.
     */
    fun onSpeed(tMs: Long, speedMsIn: Float, reliable: Boolean = true) {
        speedMs = speedMsIn.coerceAtLeast(0f)
        if (inTurn) turnMaxSpeedKmh = max(turnMaxSpeedKmh, speedMs * 3.6f)
        if (!reliable) return

        speedHist.addLast(tMs to speedMs)
        while (speedHist.size > 1 && tMs - speedHist.first().first > cfg.gpsWindowMs + 1_000L) {
            speedHist.removeFirst()
        }
        // Reference fix: the one whose age is closest to gpsWindowMs (at least 0.9 s old).
        val ref = speedHist.filter { tMs - it.first >= 900L }
            .minByOrNull { abs((tMs - it.first) - cfg.gpsWindowMs) } ?: return
        val dtS = (tMs - ref.first) / 1000f
        val dv = (speedMs - ref.second) / dtS            // m/s², + = accelerating

        if (dv < 0f) maxDecelMs2 = max(maxDecelMs2, -dv) else maxAccelMs2 = max(maxAccelMs2, dv)

        val recentSensorPeak = if (tMs - sustainedLongPeakT <= 3_000L) sustainedLongPeak else 0f
        if (handling(tMs)) return

        // Hard brake: GPS confirms speed is dropping fast AND accelerometer saw it sustained.
        val brakeSensorOk = if (hasAccelSensor) recentSensorPeak >= cfg.hardBrakeSensorMs2
                            else -dv >= cfg.hardBrakeSensorMs2
        if (-dv >= cfg.hardBrakeGpsMs2 && brakeSensorOk &&
            ref.second * 3.6f >= cfg.minBrakeSpeedKmh &&
            tMs - lastBrakeT >= cfg.eventCooldownMs
        ) {
            hardBrakes++; lastBrakeT = tMs; pending += Event.HARD_BRAKE
            maxDecelMs2 = max(maxDecelMs2, recentSensorPeak)
            sustainedLongPeak = 0f
        }

        val accelSensorOk = if (hasAccelSensor) recentSensorPeak >= cfg.hardAccelSensorMs2
                            else dv >= cfg.hardAccelSensorMs2
        if (dv >= cfg.hardAccelGpsMs2 && accelSensorOk &&
            speedMs * 3.6f >= cfg.minAccelEndSpeedKmh &&
            tMs - lastAccelEvtT >= cfg.eventCooldownMs
        ) {
            hardAccels++; lastAccelEvtT = tMs; pending += Event.HARD_ACCEL
            maxAccelMs2 = max(maxAccelMs2, recentSensorPeak)
            sustainedLongPeak = 0f
        }
    }

    /**
     * Trip paused: forget short-term history so the speed jump across the pause gap isn't
     * read as a hard brake/accel, and any half-finished turn is dropped. Totals are kept.
     */
    fun onPaused() {
        speedHist.clear()
        inTurn = false; turnAngle = 0f; turnQuietSince = -1L; sharpFiredThisTurn = false
        longAboveSince = -1L; latAboveSince = -1L
        sustainedLongPeak = 0f; sustainedLongPeakT = -1L
        lastAccelT = -1L; lastGyroT = -1L
        gSinceFix = 0f
        pending.clear()
    }

    /** Peak horizontal G since the previous call. Used for the per-point G-force chart. */
    fun consumeGSinceFix(): Float = gSinceFix.also { gSinceFix = 0f }

    /** Events detected since the previous call (each reported once). */
    fun consumeEvents(): Set<Event> = pending.toSet().also { pending.clear() }

    // ---- Internals ------------------------------------------------------------------------

    private fun latAccel(): Float = speedMs * abs(yawS)

    private fun handling(tMs: Long) = tMs < handlingUntil

    private fun updateTurn(tMs: Long, dtMs: Long) {
        val speedKmh = speedMs * 3.6f
        val absYaw = abs(yawS)
        if (!inTurn) {
            if (absYaw >= cfg.turnStartYawRad && speedKmh >= cfg.minTurnSpeedKmh) {
                inTurn = true
                turnAngle = 0f
                turnQuietSince = -1L
                turnMaxSpeedKmh = speedKmh
                sharpFiredThisTurn = false
            }
            return
        }
        turnAngle += yawS * dtMs / 1000f
        turnMaxSpeedKmh = max(turnMaxSpeedKmh, speedKmh)
        if (absYaw < cfg.turnEndYawRad) {
            if (turnQuietSince < 0) turnQuietSince = tMs
            if (tMs - turnQuietSince >= cfg.turnEndHoldMs) finishTurn()
        } else {
            turnQuietSince = -1L
        }
    }

    private fun finishTurn() {
        val deg = Math.toDegrees(turnAngle.toDouble()).toFloat()
        if (abs(deg) >= cfg.turnMinAngleDeg) {
            if (deg > 0) leftTurns++ else rightTurns++
            topCornerSpeedKmh = max(topCornerSpeedKmh, turnMaxSpeedKmh)
        }
        inTurn = false
        turnAngle = 0f
    }

    private fun updateSharpTurn(tMs: Long) {
        val lat = latAccel()
        // Corroborate: a phone fixed in a cornering car feels centripetal acceleration too.
        val corroborated = !hasAccelSensor || horizMag >= 0.6f * lat
        val above = lat >= cfg.sharpTurnLatMs2 && corroborated &&
            speedMs * 3.6f >= cfg.minSharpTurnSpeedKmh
        latAboveSince = trackSustain(above, latAboveSince, tMs)
        if (latAboveSince >= 0 && tMs - latAboveSince >= cfg.sharpTurnSustainMs &&
            !sharpFiredThisTurn && tMs - lastSharpT >= cfg.eventCooldownMs
        ) {
            sharpTurns++
            lastSharpT = tMs
            sharpFiredThisTurn = true
            pending += Event.SHARP_TURN
            topCornerSpeedKmh = max(topCornerSpeedKmh, speedMs * 3.6f)
        }
    }

    private fun trackSustain(cond: Boolean, since: Long, tMs: Long): Long =
        if (cond) (if (since < 0) tMs else since) else -1L

    private fun alpha(dtMs: Long, tauMs: Float): Float =
        if (dtMs <= 0) 1f else (1f - exp(-dtMs / tauMs))

    companion object {
        const val GRAVITY = 9.80665f
    }
}
