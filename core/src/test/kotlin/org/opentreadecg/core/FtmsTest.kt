package org.opentreadecg.core

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.opentreadecg.core.ftms.*

private fun bytes(vararg raw: Int) = ByteArray(raw.size) { raw[it].toByte() }

class FtmsTest {
    private val parser = FtmsTreadmillParser(InclineScaleProfile.MatrixVision15Pct)
    // All defined optional fields; u24 distance and signed fields exercise byte order.
    private val full = bytes(0xfe, 0x1f, 0xe8, 3, 0xd0, 7, 0x56, 0x34, 0x12,
        0x38, 0xff, 0xef, 0xff, 20, 0, 30, 0, 1, 2, 4, 3, 0x34, 0x12, 0x23, 1,
        9, 178, 6, 1, 1, 2, 2, 0xec, 0xff, 0x2c, 1)

    @Test fun fullWireOrder() {
        val expected = FtmsTreadmillReading(false, 10.0, 20.0, 0x123456, -20.0, -3.0, -1.7,
            2.0, 3.0, 513, 772, 0x1234, 0x123, 9, 178, 6, 257, 514, -20, 300)
        assertEquals(expected, parser.parse(full))
    }

    @ParameterizedTest @ValueSource(ints = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12])
    fun eachWireFlagIndependentlySelectsItsFields(bit: Int) {
        val speed = FtmsTreadmillReading(speedKmh = 1.0)
        val (payload, expected) = when (bit) {
            0 -> bytes() to FtmsTreadmillReading(moreData = true)
            1 -> bytes(200, 0) to speed.copy(averageSpeedKmh = 2.0)
            2 -> bytes(1, 2, 3) to speed.copy(totalDistanceM = 0x030201)
            3 -> bytes(100, 0, 20, 0) to speed.copy(rawInclinePct = 10.0, inclinePct = 1.5, rampAngleDegrees = 2.0)
            4 -> bytes(220, 0, 140, 0) to speed.copy(positiveElevationGainM = 22.0, negativeElevationGainM = 14.0)
            5 -> bytes(2, 1) to speed.copy(instantaneousPaceSecPer500M = 258)
            6 -> bytes(3, 1) to speed.copy(averagePaceSecPer500M = 259)
            7 -> bytes(10, 0, 60, 0, 1) to speed.copy(totalEnergyKcal = 10, energyPerHourKcal = 60, energyPerMinKcal = 1)
            8 -> bytes(141) to speed.copy(treadmillGripHrBpm = 141)
            9 -> bytes(8) to speed.copy(metabolicEquivalent = 8)
            10 -> bytes(4, 1) to speed.copy(elapsedTimeSec = 260)
            11 -> bytes(5, 1) to speed.copy(remainingTimeSec = 261)
            else -> bytes(255, 255, 200, 0) to speed.copy(forceOnBeltN = -1, powerOutputW = 200)
        }
        val flags = 1 shl bit
        val instant = if (bit == 0) bytes() else bytes(100, 0)
        assertEquals(expected, parser.parse(bytes(flags, flags ushr 8) + instant + payload))
    }

    @Test fun everyTruncationReturnsNull() {
        for (n in full.indices) assertNull(parser.parse(full.copyOf(n)), "length=$n")
    }

    @ParameterizedTest @ValueSource(ints = [0, 255]) fun sentinelsAreFieldLocal(invalidHr: Int) {
        val reading = parser.parse(bytes(0x88, 0x11, 0, 0, 255, 127, 255, 127, 255, 255, 0, 0,
            255, invalidHr, 255, 127, 255, 127))!!
        assertEquals(FtmsTreadmillReading(speedKmh = 0.0, energyPerHourKcal = 0), reading)
        val energy = parser.parse(bytes(128, 0, 0, 0, 0, 0, 255, 255, 1))!!
        assertEquals(0, energy.totalEnergyKcal)
        assertNull(energy.energyPerHourKcal)
        assertEquals(1, energy.energyPerMinKcal)
    }

    @Test fun customScaleAndPairingSuggestions() {
        val profile = InclineScaleProfile.Custom(0.5)
        assertEquals(-10.0, FtmsTreadmillParser(profile).parse(full)!!.inclinePct)
        assertEquals(-20.0, FtmsTreadmillParser().parse(full)!!.inclinePct)
        for (name in listOf("MATRIX", "Vision T", "jht-123"))
            assertEquals(InclineScaleProfile.MatrixVision15Pct, suggestProfileForDeviceName(name))
        assertNull(suggestProfileForDeviceName(null))
        assertNull(suggestProfileForDeviceName("Track"))
        for (bad in listOf(0.0, 5.01, Double.NaN)) assertThrows(IllegalArgumentException::class.java) {
            InclineScaleProfile.Custom(bad)
        }
        for (p in listOf(profile, InclineScaleProfile.Standard, InclineScaleProfile.MatrixVision15Pct)) {
            assertEquals(p, Json.decodeFromString<InclineScaleProfile>(Json.encodeToString<InclineScaleProfile>(p)))
        }
    }

    private val distanceFragment = bytes(5, 0, 123, 0, 0)
    private val inclineFragment = bytes(9, 0, 100, 0, 10, 0)
    private val speed = bytes(0, 0, 0x84, 3)

    @Test fun moreMoreCompleteStandalone() {
        val a = FtmsPacketAssembler(parser)
        assertNull(a.accept(distanceFragment, 0))
        assertNull(a.accept(inclineFragment, 450))
        val r = a.accept(speed, 900)!!
        assertEquals(123, r.totalDistanceM)
        assertEquals(1.5, r.inclinePct)
        assertEquals(9.0, r.speedKmh)
        assertEquals(FtmsTreadmillReading(speedKmh = 9.0), a.accept(speed, 901))
    }

    @Test fun pendingFragmentsClearOnDisconnectTimeoutOrMalformedData() {
        val a = FtmsPacketAssembler()
        a.accept(distanceFragment, 0)
        a.onDisconnect()
        assertNull(a.accept(speed, 1)!!.totalDistanceM)
        a.accept(distanceFragment, 2)
        assertNull(a.accept(speed, 503)!!.totalDistanceM)
        a.accept(distanceFragment, 504)
        assertNull(a.accept(bytes(1), 505))
        assertNull(a.accept(speed, 506)!!.totalDistanceM)
    }

    @Test fun completingPacketCanInvalidateAFragmentField() {
        val a = FtmsPacketAssembler()
        a.accept(inclineFragment, 0)
        assertNull(a.accept(bytes(8, 0, 0, 0, 255, 127, 255, 127), 1)!!.inclinePct)
    }

    @Test fun legacySingleBytePaceFallbackPreservesFollowingFields() {
        // flags: bit 5 (inst pace), bit 6 (avg pace), bit 7 (energy), bit 8 (hr) = 0x01E0
        val legacyPacket = bytes(
            0xE0, 0x01,
            0xE8, 0x03, // speed = 10.00 km/h
            2,          // 1-byte inst pace = 0.2 km/min (~150 s/500m)
            2,          // 1-byte avg pace = 0.2 km/min
            50, 0, 300, 0, 5, // energy total=50, perHour=300, perMin=5
            142,        // grip HR = 142
        )
        assertNull(parser.parse(legacyPacket))
        val decoded = parser.parseWithLegacyPaceFallback(legacyPacket)!!
        assertEquals(10.0, decoded.speedKmh)
        assertEquals(50, decoded.totalEnergyKcal)
        assertEquals(142, decoded.treadmillGripHrBpm)
    }
}
