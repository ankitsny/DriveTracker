package com.drivetracker.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Simulates a car with the phone mounted at an arbitrary orientation.
 * Car frame: x = right, y = forward, z = up. Yaw > 0 = turning left (CCW from above).
 */
class DrivingEventDetectorTest {

    /** Rotation car→phone. Default: phone in a dash mount, tilted back 70°, rotated 25°. */
    private class Mount(pitchDeg: Double = 70.0, rollDeg: Double = 25.0, yawDeg: Double = 10.0) {
        private val m: Array<DoubleArray>
        init {
            val p = Math.toRadians(pitchDeg); val r = Math.toRadians(rollDeg); val y = Math.toRadians(yawDeg)
            val rx = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(p), -sin(p)), doubleArrayOf(0.0, sin(p), cos(p)))
            val ry = arrayOf(doubleArrayOf(cos(r), 0.0, sin(r)), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(-sin(r), 0.0, cos(r)))
            val rz = arrayOf(doubleArrayOf(cos(y), -sin(y), 0.0), doubleArrayOf(sin(y), cos(y), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
            m = mul(mul(rx, ry), rz)
        }
        fun apply(v: DoubleArray) = FloatArray(3) { i -> (m[i][0] * v[0] + m[i][1] * v[1] + m[i][2] * v[2]).toFloat() }
        private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>) =
            Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { k -> a[i][k] * b[k][j] } } }
    }

    private class Sim(val mount: Mount = Mount(), val d: DrivingEventDetector = DrivingEventDetector()) {
        var t = 0L
        var speed = 0.0       // m/s
        var heading = 0.0
        private var lastGps = 0L

        /** Drive for [ms] with longitudinal accel [aLon] m/s² and yaw rate [yaw] rad/s. */
        fun drive(ms: Long, aLon: Double = 0.0, yaw: Double = 0.0, vertical: (Long) -> Double = { 0.0 },
                  offAxisGyro: Double = 0.0) {
            val end = t + ms
            while (t < end) {
                t += 20 // 50 Hz
                speed = (speed + aLon * 0.02).coerceAtLeast(0.0)
                heading += yaw * 0.02
                val aLat = -speed * yaw   // centripetal: left turn → accel toward -x (left)
                val g = mount.apply(doubleArrayOf(0.0, 0.0, 9.81))
                d.onGravity(g[0], g[1], g[2])
                val a = mount.apply(doubleArrayOf(aLat, aLon, vertical(t)))
                d.onLinearAccel(t, a[0], a[1], a[2])
                val w = mount.apply(doubleArrayOf(offAxisGyro, 0.0, yaw))
                d.onGyro(t, w[0], w[1], w[2])
                if (t - lastGps >= 1000) { lastGps = t; d.onSpeed(t, speed.toFloat()); d.consumeGSinceFix() }
            }
        }
        fun cruise(kmh: Double, ms: Long) { speed = kmh / 3.6; drive(ms) }
    }

    @Test fun hardBrake_isDetected_onceForOneStop() {
        val s = Sim()
        s.cruise(60.0, 5_000)
        s.drive(3_000, aLon = -5.0)          // ≈ 0.5 g emergency stop
        s.drive(3_000)
        assertEquals(1, s.d.hardBrakes)
        assertTrue(s.d.maxDecelMs2 > 4f)
    }

    @Test fun normalBraking_isNotFlagged() {
        val s = Sim()
        s.cruise(60.0, 5_000)
        s.drive(8_000, aLon = -2.0)          // ≈ 0.2 g, a normal stop
        s.drive(3_000)
        assertEquals(0, s.d.hardBrakes)
    }

    @Test fun potholesAndBumps_produceNoEvents() {
        val s = Sim()
        s.cruise(40.0, 2_000)
        // Repeated 1.5 g vertical spikes lasting 100 ms, while slowing gently
        s.drive(10_000, aLon = -0.5, vertical = { t -> if (t % 1_000 < 100) 15.0 else 0.0 })
        assertEquals(0, s.d.hardBrakes)
        assertEquals(0, s.d.sharpTurns)
        assertTrue("vertical bumps must not show up as horizontal G", s.d.peakG < 0.2f)
    }

    @Test fun cityRightTurn_isCountedButNotSharp() {
        val s = Sim()
        s.cruise(20.0, 3_000)
        s.drive(4_000, yaw = -Math.PI / 2 / 4)  // 90° right over 4 s at 20 km/h → ~0.22 g
        s.drive(3_000)
        assertEquals(1, s.d.rightTurns)
        assertEquals(0, s.d.leftTurns)
        assertEquals(0, s.d.sharpTurns)
    }

    @Test fun fastLeftCorner_isSharp() {
        val s = Sim()
        s.cruise(60.0, 3_000)
        s.drive(3_000, yaw = 0.4)            // 16.7 m/s × 0.4 = 6.7 m/s² ≈ 0.68 g
        s.drive(3_000)
        assertEquals(1, s.d.sharpTurns)
        assertEquals(1, s.d.leftTurns)
        assertTrue(s.d.topCornerSpeedKmh > 55f)
    }

    @Test fun laneChange_isNotATurn() {
        val s = Sim()
        s.cruise(80.0, 3_000)
        s.drive(1_500, yaw = 0.08); s.drive(1_500, yaw = -0.08)
        s.drive(3_000)
        assertEquals(0, s.d.leftTurns + s.d.rightTurns)
        assertEquals(0, s.d.sharpTurns)
    }

    @Test fun pickingUpThePhone_isIgnored() {
        val s = Sim()
        s.cruise(50.0, 3_000)
        // Phone rotated about a horizontal axis at 3 rad/s with some yaw coupling, plus jerky accel
        s.drive(1_500, yaw = 1.2, offAxisGyro = 3.0, vertical = { 6.0 })
        s.drive(3_000)
        assertEquals(0, s.d.sharpTurns)
        assertEquals(0, s.d.leftTurns + s.d.rightTurns)
        assertEquals(0, s.d.hardBrakes)
    }

    @Test fun landscapeMount_turnDirectionIsCorrect() {
        val s = Sim(Mount(pitchDeg = 90.0, rollDeg = 90.0, yawDeg = 0.0))
        s.cruise(30.0, 3_000)
        s.drive(4_000, yaw = Math.PI / 2 / 4)   // left
        s.drive(3_000)
        s.drive(4_000, yaw = -Math.PI / 2 / 4)  // right
        s.drive(3_000)
        assertEquals(1, s.d.leftTurns)
        assertEquals(1, s.d.rightTurns)
    }

    @Test fun hardLaunch_isHardAccel() {
        val s = Sim()
        s.cruise(0.0, 2_000)
        s.drive(4_000, aLon = 4.0)
        s.drive(2_000)
        assertEquals(1, s.d.hardAccels)
        assertEquals(0, s.d.hardBrakes)
    }

    @Test fun gForcePerFix_reflectsHorizontalPeak() {
        val s = Sim()
        s.cruise(60.0, 3_000)
        s.drive(2_000, aLon = -4.9)         // 0.5 g
        assertTrue("peak G ${s.d.peakG}", s.d.peakG in 0.4f..0.6f)
    }
}
