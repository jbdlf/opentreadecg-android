package org.opentreadecg.core

import java.io.File
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.util.Locale
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.opentreadecg.core.ecg.*
import org.opentreadecg.core.export.sha256Hex

class EcgTest {
    @field:TempDir lateinit var dir: File
    private val epoch = Instant.parse("2026-01-01T00:00:00Z").epochSecond * 1_000_000_000L
    private val header = "UNIX Timestamp,ECG,HR,RR,Marker\n"

    @Test fun anchorPairsLastSampleWithReception() {
        val a = EcgTimestampAnchorer()
        assertEquals(0, a.anchorBatch(longArrayOf(), epoch, 0).size)
        assertArrayEquals(longArrayOf(epoch - 20, epoch - 10, epoch),
            a.anchorBatch(longArrayOf(50, 60, 70), epoch, 900))
        assertEquals(70L, a.anchorSensorNs)
        assertEquals(900L, a.anchorMonotonicNs)
        assertArrayEquals(longArrayOf(epoch + 10, epoch + 11),
            a.anchorBatch(longArrayOf(80, 80), epoch + 60_000_000_000, 910))
        assertEquals(10L, a.lastGapNs)
    }

    @Test fun sensorRollbackTo2019AndDriftPreservePhysicalGaps() {
        val a = EcgTimestampAnchorer()
        val sensor = epoch - Instant.parse("2000-01-01T00:00:00Z").epochSecond * 1_000_000_000L
        val reset = sensor - 7L * 365 * 86400 * 1_000_000_000
        a.anchorBatch(longArrayOf(sensor), epoch, 0)
        val dropout = 15_000_000_000L
        assertEquals(epoch + dropout, a.anchorBatch(longArrayOf(sensor + dropout), epoch, dropout).single())
        assertEquals(0, a.clockResetCount)
        val arrival = dropout + 5_000_000_000
        assertArrayEquals(longArrayOf(epoch + arrival - 20, epoch + arrival),
            a.anchorBatch(longArrayOf(reset - 20, reset), epoch + arrival, arrival))
        assertEquals(4_999_999_980L, a.lastGapNs)
        assertEquals(1, a.clockResetCount)
        assertEquals(epoch + arrival + 1_000_000_000,
            a.anchorBatch(longArrayOf(reset + 4_000_000_000), epoch, arrival + 1_000_000_000).single())
        assertEquals(2, a.clockResetCount)
    }

    @Test fun continuousBatchesSurviveBleStallsLateFirstBatchAnd12hCrystalDrift() {
        val step = 7_692_308L
        val a = EcgTimestampAnchorer()
        var sensor = 1_000_000_000L
        var mono = 5_000_000_000L

        // Batch 1 arrives 2.5 s late; subsequent batches arrive cleanly
        val b1 = LongArray(73) { i -> sensor + i * step }
        val u1 = a.anchorBatch(b1, epoch, mono + 2_500_000_000L)
        sensor = b1.last() + step

        // Simulate 5-second BLE stall followed by burst delivery of 10 intact batches
        mono += 7_500_000_000L
        var prevLast = u1.last()
        repeat(10) {
            val batch = LongArray(73) { i -> sensor + i * step }
            val mapped = a.anchorBatch(batch, epoch + mono, mono)
            assertEquals(step, mapped.first() - prevLast)
            for (i in 1 until mapped.size) assertEquals(step, mapped[i] - mapped[i - 1])
            prevLast = mapped.last()
            sensor = batch.last() + step
            mono += 1_000_000L // burst delivery 1 ms apart
        }
        assertEquals(0, a.clockResetCount)

        // Simulate 12 hours of continuous streaming with +50 ppm crystal offset (~2.16 s cumulative)
        val bLate = LongArray(73) { i -> sensor + i * step }
        val uLate = a.anchorBatch(bLate, epoch + 12L * 3600_000_000_000L, mono + 12L * 3600_000_000_000L + 2_160_000_000L)
        assertEquals(0, a.clockResetCount)
        assertEquals(step, uLate.first() - prevLast)
        for (i in 1 until uLate.size) assertEquals(step, uLate[i] - uLate[i - 1])

        // Simulate true sensor clock rollback where re-anchored batch would land behind last emitted timestamp
        val rollbackBatch = LongArray(73) { i -> 100_000_000L + i * step }
        val uRollback = a.anchorBatch(rollbackBatch, epoch, mono)
        assertEquals(1, a.clockResetCount)
        assertEquals(step, uRollback.first() - uLate.last())
        for (i in 1 until uRollback.size) assertEquals(step, uRollback[i] - uRollback[i - 1])
    }

    @Test fun durableSyncedOffsetOnlyAdvancesOnSyncAndLatestHrReplacesQueue() {
        val w = EcgCsvWriter(dir, "durable")
        repeat(10) { w.onHeartRate(100 + it, rrsMs = listOf(800), arrivalUnixNs = epoch - 20_000_000_000L) }
        w.onHeartRate(145, rrsMs = listOf(650), arrivalUnixNs = epoch)
        w.writeSample(epoch, 500)
        assertNotNull(w.currentPartFile())
        assertEquals(0L, w.lastSyncedByteOffset())
        assertTrue(w.currentPartByteOffset() > 0L)
        w.flushAndSync()
        assertEquals(w.currentPartByteOffset(), w.lastSyncedByteOffset())
        val result = w.close()
        val lines = result.parts.single().file.readLines()
        assertEquals(2, lines.size)
        // Latest HR (145) attached once; fresh RR (650.00) attached; 10 stale RRs (> 15s old) kept in trailingRrMs
        assertTrue(lines[1].endsWith(",145,650.00,"))
        assertEquals(10, result.trailingRrMs.size)
    }

    @Test fun fifoRrPlacementMarkerQuotesAndTrailingEvents() {
        val writer = EcgCsvWriter(dir, "trace")
        val oldLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            writer.onHeartRate(65, listOf(1024, 512, -2), listOf(99))
            writer.addMarker(epoch, "rest, \"quiet\"\nnow")
            writer.writeSample(epoch, 1075)
            writer.writeSample(epoch + 1, -25)
            writer.onHeartRate(0, rrsMs = listOf(0, 900))
            writer.writeSample(epoch + 2, 0)
        } finally { Locale.setDefault(oldLocale) }
        writer.flushAndSync()
        val text = header + "$epoch,1.0750,65,1000.00,\"rest, \"\"quiet\"\" now\"\n" +
            "${epoch + 1},-0.0250,,500.00,\n${epoch + 2},0.0000,,900.00,\n"
        val file = File(dir, "trace-1.csv")
        assertEquals(text, file.readText())
        assertEquals(file.length(), writer.currentPartByteOffset())
        writer.onHeartRate(67, listOf(1024, 768))
        writer.addMarker(epoch + 3, "finish")
        val result = writer.close()
        assertEquals(listOf(1000.0, 750.0), result.trailingRrMs)
        assertEquals(listOf(67), result.trailingHeartRatesBpm)
        assertEquals(listOf(EcgMarker(epoch + 3, "finish")), result.trailingMarkers)
        assertEquals(3L, result.sampleCount)
        assertEquals(2L, result.durationNs)
        assertEquals(EcgPart(file, file.length(), sha256Hex(file)), result.parts.single())
        assertEquals(result, writer.close())
        assertEquals(EcgValidation(3, epoch, epoch + 2), EcgCsvValidator.validate(listOf(file)))
    }

    @Test fun exactUtf8CapacityAndGapAtBoundary() {
        val row = "$epoch,1.0000,,,á🫀\n"
        val capacity = (header + row).toByteArray().size.toLong()
        val writer = EcgCsvWriter(dir, "ecg", capacity)
        writer.addMarker(epoch, "á🫀")
        writer.writeSample(epoch, 1000)
        assertEquals(capacity, writer.currentPartByteOffset())
        writer.writeSample(epoch + 10_000_000_000, 1000)
        writer.writeSample(epoch + 20_000_000_001, 1000)
        val files = writer.close().parts.map { it.file }
        assertEquals(listOf("ecg-1.csv", "ecg-2.csv", "ecg_g2-1.csv"), files.map { it.name })
        assertEquals(row, files.first().readText().removePrefix(header))
        assertEquals(3L, EcgCsvValidator.validate(files.reversed()).sampleCount)
        val wrong = File(dir, "ecg-3.csv")
        files.last().copyTo(wrong)
        assertThrows(IllegalArgumentException::class.java) { EcgCsvValidator.validate(files.take(2) + wrong) }
    }

    @Test fun writerRejectsDuplicateTimestampsAndOutOfBoundsDurationBeforeAppending() {
        val w = EcgCsvWriter(dir, "trace")
        w.writeSample(epoch, 100)
        val size = w.currentPartByteOffset()
        for (bad in listOf(epoch, epoch - 1, epoch + 14 * 3600_000_000_000L + 1)) {
            assertThrows(IllegalArgumentException::class.java) { w.writeSample(bad, 100) }
        }
        assertEquals(size, w.currentPartByteOffset())
        assertEquals(1L, w.close().sampleCount)
        assertThrows(IllegalArgumentException::class.java) { EcgCsvWriter(dir, "trace", 128_000_001) }
    }

    @Test fun rotationSortsNumericPartTenAndRejectsMissingParts() {
        val writer = EcgCsvWriter(dir, "session", (header + "$epoch,0.0000,,,\n").length.toLong())
        repeat(12) { writer.writeSample(epoch + it, 0) }
        val files = writer.close().parts.map { it.file }
        assertEquals(12, files.size)
        assertEquals(12L, EcgCsvValidator.validate(files.sortedBy { it.name }).sampleCount)
        assertThrows(IllegalArgumentException::class.java) { EcgCsvValidator.validate(files.drop(1)) }
    }

    @Test fun longGapInsidePartPreservedAndOversizeRowRejectedBeforeWrite() {
        val writer = EcgCsvWriter(dir, "test", 120)
        writer.writeSample(epoch, 0)
        writer.writeSample(epoch + 12_000_000_000, 0)
        val size = writer.currentPartByteOffset()
        writer.addMarker(epoch, "á".repeat(60))
        assertThrows(IllegalArgumentException::class.java) { writer.writeSample(epoch + 13_000_000_000, 0) }
        assertEquals(size, writer.currentPartByteOffset())
        val r = writer.close()
        assertEquals(1, r.trailingMarkers.size)
        assertEquals(2L, EcgCsvValidator.validate(r.parts.map { it.file }).sampleCount)
    }

    @ParameterizedTest @ValueSource(strings = [
        "bad,0,,,", "9223372036854775808,0,,,", "1,0x1.0p0,,,", "1,NaN,,,", "1,Infinity,,,", "1,1,0,,",
        "1,1,,Infinity,", "1,1,,-1,", "1,1,,,a,b", "1,1,,,a\"b", "1,1,,,\"unterminated", "1,1,,,\"x\"y\"",
        "1,1,,,\n1,2,,,", "1,1,,,\r",
    ])
    fun validatorRejectsInvalidRows(row: String) {
        val file = File(dir, "bad-1.csv").apply { writeText(header + row + "\n") }
        assertThrows(IllegalArgumentException::class.java) { EcgCsvValidator.validate(listOf(file)) }
    }

    @Test fun validatorRejectsMalformedUtf8BomTornLineAndOversizeFile() {
        val file = File(dir, "test-1.csv")
        file.writeBytes((header + "1,1,,,").toByteArray() + byteArrayOf(0xc3.toByte(), 10))
        assertThrows(CharacterCodingException::class.java) { EcgCsvValidator.validate(listOf(file)) }
        for (text in listOf("\ufeff" + header + "1,1,,,\n", header + "1,1,,,", header)) {
            file.writeText(text)
            assertThrows(IllegalArgumentException::class.java) { EcgCsvValidator.validate(listOf(file)) }
        }
        java.io.RandomAccessFile(file, "rw").use { it.setLength(128_000_001) }
        assertThrows(IllegalArgumentException::class.java) { EcgCsvValidator.validate(listOf(file)) }
    }
}
