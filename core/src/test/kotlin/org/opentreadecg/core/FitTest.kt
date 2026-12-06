package org.opentreadecg.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opentreadecg.core.cli.main
import org.opentreadecg.core.ecg.EcgCsvValidator
import org.opentreadecg.core.fit.*
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.workout.WorkoutSessionEngine

class FitTest {
    private val start = Instant.parse("2026-03-15T10:00:00Z").toEpochMilli()
    private val fitStart = start / 1000 - 631065600L

    private fun workout() = WorkoutSessionEngine(autoLapDistanceM = 20.0).run {
        start(start)
        fun reading(t: Int, d: Int, grade: Double) {
            onFtmsReading(FtmsTreadmillReading(speedKmh = 7.2, totalDistanceM = d, inclinePct = grade,
                totalEnergyKcal = 30 + t, treadmillGripHrBpm = 193), start + t * 1000)
        }
        reading(0, 50, 3.25)
        tick(start)
        reading(1, 70, 6.25)
        onPolarHeartRate(133, start + 1000)
        tick(start + 1000)
        pause(start + 1750)
        resume(start + 3500)
        reading(3, 100, 0.0)
        tick(start + 3500)
        triggerManualLap(start + 3600)
        reading(4, 115, -12.5)
        tick(start + 4000)
        finish(start + 4200)
    }

    @Test fun timestampsGradesAndEventOrderMatchTheWire() {
        val r = workout()
        val bytes = FitActivityWriter.encode(r.copy(samples = r.samples.mapIndexed { i, s ->
            if (i == 3) s.copy(cadenceSpm = 170.0) else s
        }))
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(14, header.get(0).toInt())
        assertEquals(0x20, header.get(1).toInt())
        assertEquals(21126, header.getShort(2).toInt())
        assertEquals(bytes.size - 16, header.getInt(4))
        val summary = FitSummaryReader.read(bytes)
        assertEquals(fitStart, summary.messages.first().fields[4])
        val sequence = summary.messages.filter { it.globalNumber in 20..21 }
        assertEquals(listOf(21, 20, 20, 21, 21, 20, 20, 21), sequence.map { it.globalNumber })
        assertEquals(listOf(0, 0, 1, 1, 3, 3, 4, 4).map { fitStart + it }, sequence.map { it.fields[253] })
        assertEquals(listOf(0L, 1L, 0L, 4L), sequence.filter { it.globalNumber == 21 }.map { it.fields[1] })
        assertEquals(listOf(325L, 625L, 0L, -1250L), summary.records.map { it.fields[9] })
        assertEquals(listOf(null, 133L, 133L, 133L), summary.records.map { it.fields[3] })
        assertEquals(listOf(null, null, null, 85L), summary.records.map { it.fields[4] })
        assertEquals(3500L, summary.records.last().fields[5])
        assertEquals(2000L, summary.records.last().fields[73])
        assertEquals(2497L, summary.records.last().fields[78])
    }

    @Test fun lapIndicesDurationsAndPositiveDescent() {
        val summary = FitSummaryReader.read(FitActivityWriter.encode(workout()))
        assertEquals(35.0, summary.distanceM)
        assertEquals(1L, summary.totalAscentM)
        assertEquals(2L, summary.totalDescentM)
        assertEquals(2L, summary.caloriesKcal)
        assertEquals(2450L, summary.timerMs)
        assertEquals(4200L, summary.session.fields[7])
        assertEquals(0L, summary.session.fields[25])
        assertEquals(3L, summary.session.fields[26])
        assertEquals(listOf(0L, 1L, 2L), summary.laps.map { it.fields[254] })
        assertEquals(listOf(2L, 0L, 7L), summary.laps.map { it.fields[24] })
        assertEquals(listOf(0L, 0L, 2L), summary.laps.map { it.fields[22] })
        assertEquals(34, summary.messages.last().globalNumber)
    }

    @Test fun eachChecksumIsIndependentlyEnforced() {
        val good = FitActivityWriter.encode(workout())
        val header = good.clone()
        header[12] = (header[12].toInt() xor 1).toByte()
        // Supply a valid whole-file CRC for the corrupted header.
        var crc = 0
        for (i in 0 until header.size - 2) {
            var data = header[i].toInt()
            repeat(8) {
                val carry = (data xor crc) and 1
                crc = crc ushr 1
                if (carry != 0) crc = crc xor 0xa001
                data = data ushr 1
            }
        }
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(header.size - 2, crc.toShort())
        assertTrue(assertThrows(IllegalArgumentException::class.java) { FitSummaryReader.read(header) }
            .message!!.contains("header CRC"))
        val payload = good.clone()
        payload[payload.size - 3] = (payload[payload.size - 3].toInt() xor 1).toByte()
        assertTrue(assertThrows(IllegalArgumentException::class.java) { FitSummaryReader.read(payload) }
            .message!!.contains("file CRC"))
    }

    @Test fun fixtureGeneratorIsRepeatableAndProducesMatchedRPeaks(@TempDir dir: File) {
        repeat(2) { main(arrayOf(dir.path)) }
        val files = dir.listFiles()!!.filter { it.extension == "csv" }.sortedBy { it.name }
        assertEquals(listOf("synthetic_ecg-1.csv", "synthetic_ecg-2.csv"), files.map { it.name })
        assertEquals(4550L, EcgCsvValidator.validate(files).sampleCount)
        val rows = files.flatMap { it.readLines().drop(1) }.map { it.split(',', limit = 5) }
        val mv = rows.map { it[1].toDouble() }
        val peaks = (1 until mv.lastIndex).filter { mv[it] > 0.8 && mv[it] > mv[it-1] && mv[it] > mv[it+1] }
        assertTrue(peaks.size in 37..39)
        peaks.zipWithNext().forEach { (a,b) ->
            assertEquals((b - a) * 1000.0 / 130, rows[b][3].toDouble(), 0.51)
        }
        assertEquals(listOf("supine", "standing", "effort_start", "effort_end", "\"rest, seated\""),
            rows.map { it[4] }.filter { it.isNotEmpty() })
        val fit = FitSummaryReader.read(File(dir, "synthetic_workout.fit"))
        assertEquals(2200.0, fit.distanceM)
        assertEquals(20_000L, fit.session.fields[7]!! - fit.timerMs!!)
        assertTrue(fit.totalAscentM!! > 0 && fit.totalDescentM!! > 0 && fit.caloriesKcal!! > 0)
        assertEquals(listOf(2L, 0L, 2L, 7L), fit.laps.map { it.fields[24] })
    }
}
