package org.opentreadecg.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentreadecg.app.ble.ftms.FtmsBleController
import org.opentreadecg.app.ble.ftms.FtmsStreamDecoder
import org.opentreadecg.app.ble.ftms.isTreadmillAdvertisement
import org.opentreadecg.core.ftms.InclineScaleProfile

class FtmsDecodingTest {
    private fun packet(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }

    // Flags 0x0020 (instantaneous pace), speed 10.00 km/h.
    private val legacyPace = packet(0x20, 0x00, 0xE8, 0x03, 0x05)
    private val strictPace = packet(0x20, 0x00, 0xE8, 0x03, 0xB4, 0x00)

    @Test
    fun switchesToLegacyPaceAfterThreeConsecutiveMatches() {
        val decoder = FtmsStreamDecoder()
        assertNull(decoder.accept(legacyPace, 0))
        assertNull(decoder.accept(legacyPace, 1000))
        assertFalse(decoder.legacySingleBytePace)
        assertEquals(10.0, decoder.accept(legacyPace, 2000)!!.speedKmh!!, 0.0)
        assertTrue(decoder.legacySingleBytePace)
        decoder.profile = InclineScaleProfile.MatrixVision15Pct
        assertNotNull("Survives a profile change", decoder.accept(legacyPace, 3000))
    }

    @Test
    fun strictOrMalformedPacePacketsResetTheStreak() {
        val decoder = FtmsStreamDecoder()
        repeat(2) { decoder.accept(legacyPace, 0) }
        assertNotNull(decoder.accept(strictPace, 0))
        repeat(2) { decoder.accept(legacyPace, 0) }
        assertNull(decoder.accept(packet(0x20, 0x00, 0xE8), 0))
        repeat(2) { decoder.accept(legacyPace, 0) }
        assertFalse(decoder.legacySingleBytePace)
        assertNull(decoder.accept(byteArrayOf(), 0))
    }

    @Test
    fun profileScalesIncline() {
        val decoder = FtmsStreamDecoder(InclineScaleProfile.MatrixVision15Pct)
        val reading = decoder.accept(packet(0x08, 0x00, 0xE8, 0x03, 0x64, 0x00, 0x00, 0x00), 0)!!
        assertEquals(10.0, reading.rawInclinePct!!, 1e-9)
        assertEquals(1.5, reading.inclinePct!!, 1e-9)
    }

    @Test
    fun advertisementFilterUsesMachineTypeThenUuidThenName() {
        assertTrue(isTreadmillAdvertisement(null, true, packet(1, 1, 0)))
        assertFalse(isTreadmillAdvertisement("Indoor bike", true, packet(1, 0x20, 0)))
        assertTrue(isTreadmillAdvertisement(null, true, null))
        assertTrue(isTreadmillAdvertisement("MATRIX TF50", false, null))
        assertFalse(isTreadmillAdvertisement("Headphones", false, null))
        assertFalse(isTreadmillAdvertisement(null, false, null))
    }

    @Test
    fun truncatedStandardPacketsDoNotCorruptSubsequentValidStandardPacket() {
        val decoder = FtmsStreamDecoder()
        // Flags 0x0120 (bit 5 instantaneous pace + bit 8 grip HR): standard = 7 bytes, missing last byte = 6 bytes (matches 1-byte pace)
        val truncatedStandard = packet(0x20, 0x01, 0xE8, 0x03, 0xB4, 0x00)
        val validStandard = packet(0x20, 0x01, 0xE8, 0x03, 0xB4, 0x00, 120)
        repeat(3) { decoder.accept(truncatedStandard, it * 1000L) }
        val decoded = decoder.accept(validStandard, 3000L)!!
        assertEquals(180, decoded.instantaneousPaceSecPer500M)
        assertEquals(120, decoded.treadmillGripHrBpm)
        assertFalse(decoder.legacySingleBytePace)

        // Disconnect clears legacy detection state too.
        repeat(3) { decoder.accept(legacyPace, it * 1000L) }
        assertTrue(decoder.legacySingleBytePace)
        decoder.onDisconnect()
        assertFalse(decoder.legacySingleBytePace)
    }

    @Test
    fun reconnectBackoffGrowsAndIsBounded() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L),
            (1..7).map(FtmsBleController::reconnectDelayMs))
        assertEquals(30_000L, FtmsBleController.reconnectDelayMs(10_000))
    }
}
