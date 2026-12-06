package com.drivetracker.tpms

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Decodes a Treel / "Smart Tyre Car & Bike" TPMS BLE advertisement into pressure, temperature and
 * battery. Pure and deterministic so it can be unit tested without Bluetooth hardware.
 *
 * Reverse-engineered from the Smart Tyre app (com.treel.android 5.1.0) so the owner can read their
 * own sensors without that app's account/permissions. Two on-air formats exist:
 *
 *  - Encrypted (current sensors): advertised with 16-bit service UUID 0xFFE0. A 16-byte block at
 *    advertisement offset 15 is AES-ECB (no padding) decrypted with a fixed key; the plaintext
 *    holds temperature, pressure and battery. (app: bn.t.c / zm.b.f62414r0)
 *  - iBeacon (legacy sensors): Apple iBeacon whose proximity UUID is the fixed Treel UUID; pressure
 *    and temperature sit in the minor and tx-power bytes. (app: bn.b.v + presenter L2 path)
 */
object TpmsParser {

    /** Fixed AES key compiled into the Smart Tyre app (bn.t / zm.b.f62414r0). */
    private val AES_KEY = "#@Trl2018-lespl\$".toByteArray(Charsets.UTF_8)

    /** Legacy iBeacon proximity UUID that marks a Treel sensor (bn.a.f11294c). */
    private val LEGACY_UUID = byteArrayOf(
        0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(),
        0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(),
        0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(),
        0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xe0.toByte(),
    )

    /** @return a reading if [scanRecord] is a Treel TPMS advertisement, else null. */
    fun parse(mac: String, scanRecord: ByteArray): TpmsReading? =
        parseLegacy(mac, scanRecord) ?: parseEncrypted(mac, scanRecord)

    // --- Encrypted (current) ------------------------------------------------------------------

    private fun parseEncrypted(mac: String, raw: ByteArray): TpmsReading? {
        if (!hasService16Bit(raw, 0xFFE0)) return null
        if (raw.size < 31) return null
        val block = raw.copyOfRange(15, 31)
        val plain = aesDecrypt(block) ?: return null
        if (plain.size < 6) return null

        val temp = surfaceTemp(plain.copyOfRange(1, 3)) ?: return null
        val pressure = pressure(plain.copyOfRange(3, 5)) ?: return null
        val battery = (plain[5].toInt() and 0xFF).coerceAtMost(100)
        return TpmsReading(mac, pressure, temp, battery, encrypted = true)
    }

    private fun aesDecrypt(block: ByteArray): ByteArray? = try {
        Cipher.getInstance("AES/ECB/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(AES_KEY, "AES"))
            doFinal(block)
        }
    } catch (e: Exception) {
        null
    }

    // --- Legacy iBeacon -----------------------------------------------------------------------

    private fun parseLegacy(mac: String, raw: ByteArray): TpmsReading? {
        // Find the iBeacon prefix 0x02 0x15 and verify the proximity UUID (app bn.b.v).
        for (i in 2..5) {
            if (i + 24 >= raw.size) break
            if ((raw[i + 2].toInt() and 0xFF) != 0x02 || (raw[i + 3].toInt() and 0xFF) != 0x15) continue
            if (!regionMatches(raw, i + 4, LEGACY_UUID)) return null

            val minor = ((raw[i + 22].toInt() and 0xFF) * 256) + (raw[i + 23].toInt() and 0xFF)
            val txByte = raw[i + 24].toInt() and 0xFF
            val pressure = minor and 0xFF                       // app: k(minor)[1] & 255
            val temp = if (txByte > 65) txByte - 110 else 0     // app: presenter L2 path
            return TpmsReading(mac, pressure, temp, batteryPct = null, encrypted = false)
        }
        return null
    }

    // --- Field decoders (app bn.b) ------------------------------------------------------------

    /** Little-endian unsigned read (app bn.b.a). */
    private fun le(bytes: ByteArray): Int {
        var v = 0
        for (i in bytes.indices) v += (bytes[i].toInt() and 0xFF) shl (i * 8)
        return v
    }

    /** Pressure in PSI, or null when the field is the 0xFFFF "no data" sentinel (app bn.b.e/z). */
    private fun pressure(bytes: ByteArray): Int? {
        val raw = le(bytes)
        if (raw == 0xFFFF) return null
        val psi = raw / 100                 // vendor bn.b.e: Math.round(int/100) == integer truncation
        return if (psi in 0..217) psi else null
    }

    /** Surface temperature °C, sign-encoded at 0x8000, or null on sentinel (app bn.b.f/A). */
    private fun surfaceTemp(bytes: ByteArray): Int? {
        val a = le(bytes)
        if (a == 0xFFFF) return null
        val c = if (a <= 32768) a / 100 else -((a - 32768) / 100)   // vendor bn.b.f: integer division
        return if (c in -40..125) c else null
    }

    // --- Advertisement walking ----------------------------------------------------------------

    /** True if the advertisement lists the given 16-bit service UUID (AD types 0x02/0x03). */
    private fun hasService16Bit(raw: ByteArray, uuid16: Int): Boolean {
        var i = 0
        while (i < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len == 0) break
            val type = raw[i + 1].toInt() and 0xFF
            if (type == 0x02 || type == 0x03) {
                var j = i + 2
                while (j + 1 < i + 1 + len) {
                    val u = (raw[j].toInt() and 0xFF) or ((raw[j + 1].toInt() and 0xFF) shl 8)
                    if (u == uuid16) return true
                    j += 2
                }
            }
            i += len + 1
        }
        return false
    }

    private fun regionMatches(raw: ByteArray, off: Int, pattern: ByteArray): Boolean {
        if (off + pattern.size > raw.size) return false
        for (k in pattern.indices) if (raw[off + k] != pattern[k]) return false
        return true
    }
}
