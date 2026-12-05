package com.drivetracker.tpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class TpmsParserTest {

    private val key = "#@Trl2018-lespl\$".toByteArray(Charsets.UTF_8)

    private fun aesEncrypt(plain: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            doFinal(plain)
        }

    /** Builds a 31-byte advertisement: flags, 0xFFE0 service UUID, then the 16-byte block at 15. */
    private fun encryptedAdv(tempCentiC: Int, pressureCentiPsi: Int, battery: Int): ByteArray {
        val plain = ByteArray(16)
        plain[1] = (tempCentiC and 0xFF).toByte()
        plain[2] = ((tempCentiC shr 8) and 0xFF).toByte()
        plain[3] = (pressureCentiPsi and 0xFF).toByte()
        plain[4] = ((pressureCentiPsi shr 8) and 0xFF).toByte()
        plain[5] = battery.toByte()
        val block = aesEncrypt(plain)
        val adv = ByteArray(31)
        // flags
        adv[0] = 0x02; adv[1] = 0x01; adv[2] = 0x06
        // complete list of 16-bit service UUIDs: 0xFFE0
        adv[3] = 0x03; adv[4] = 0x03; adv[5] = 0xE0.toByte(); adv[6] = 0xFF.toByte()
        // filler AD so the encrypted block lands at offset 15 (matches app bn.t.c)
        adv[7] = 0x07; adv[8] = 0x16; adv[9] = 0xE0.toByte(); adv[10] = 0xFF.toByte()
        block.copyInto(adv, 15)
        return adv
    }

    @Test fun encrypted_decodesPressureTempBattery() {
        val r = TpmsParser.parse("AA:BB:CC:DD:EE:01", encryptedAdv(3200, 3500, 87))!!
        assertEquals(35, r.pressurePsi)   // 3500 / 100
        assertEquals(32, r.tempC)         // 3200 / 100
        assertEquals(87, r.batteryPct)
        assertTrue(r.encrypted)
    }

    @Test fun encrypted_negativeTemperature() {
        // sign-encoded at 0x8000: 32768 + 500 -> -5 °C
        val r = TpmsParser.parse("AA:BB:CC:DD:EE:02", encryptedAdv(32768 + 500, 3000, 90))!!
        assertEquals(-5, r.tempC)
        assertEquals(30, r.pressurePsi)
    }

    @Test fun encrypted_batteryCappedAt100() {
        val r = TpmsParser.parse("AA:BB:CC:DD:EE:03", encryptedAdv(2500, 3200, 0xFF))!!
        assertEquals(100, r.batteryPct)
    }

    @Test fun encrypted_pressureSentinelIsRejected() {
        // 0xFFFF pressure = "no data" -> not a usable reading
        assertNull(TpmsParser.parse("AA:BB:CC:DD:EE:04", encryptedAdv(2500, 0xFFFF, 80)))
    }

    @Test fun legacy_iBeaconDecodes() {
        val adv = ByteArray(31)
        adv[0] = 0x02; adv[1] = 0x01; adv[2] = 0x06
        adv[3] = 0x1A; adv[4] = 0xFF.toByte(); adv[5] = 0x4C; adv[6] = 0x00
        adv[7] = 0x02; adv[8] = 0x15
        // proximity UUID ffffffff-ffff-ffff-ffff-ffffffffffe0 at offset 9
        for (k in 0 until 15) adv[9 + k] = 0xFF.toByte()
        adv[9 + 15] = 0xE0.toByte()
        // major at 25,26 (unused), minor at 27,28, tx at 29
        adv[27] = 0x01; adv[28] = 0x22           // minor 0x0122 -> pressure 0x22 = 34
        adv[29] = 0x8C.toByte()                  // tx 140 -> temp 140-110 = 30
        val r = TpmsParser.parse("AA:BB:CC:DD:EE:05", adv)!!
        assertEquals(34, r.pressurePsi)
        assertEquals(30, r.tempC)
        assertNull(r.batteryPct)
        assertTrue(!r.encrypted)
    }

    @Test fun nonTreelAdvertisementIsIgnored() {
        val adv = byteArrayOf(0x02, 0x01, 0x06, 0x05, 0x09, 'H'.code.toByte(), 'i'.code.toByte(), 0, 0)
        assertNull(TpmsParser.parse("11:22:33:44:55:66", adv))
    }
}
