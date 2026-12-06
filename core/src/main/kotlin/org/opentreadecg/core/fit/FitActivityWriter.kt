package org.opentreadecg.core.fit

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToLong
import org.opentreadecg.core.fit.Base.*
import org.opentreadecg.core.workout.*

private class Layout(val local: Int, val global: Int, vararg val fields: Pair<Int, Base>) {
    fun define(out: ByteArrayOutputStream) {
        out.write(0x40 or local)
        out.write(0)
        out.write(0) // little endian
        out.little(global.toLong(), 2)
        out.write(fields.size)
        for ((id, base) in fields) {
            out.write(id)
            out.write(base.size)
            out.write(base.code)
        }
    }

    fun emit(out: ByteArrayOutputStream, vararg values: Number?) {
        check(values.size == fields.size)
        out.write(local)
        for (i in values.indices) {
            val base = fields[i].second
            val raw = values[i]?.toDouble()?.takeIf { it.isFinite() }?.roundToLong()
            out.little(raw?.coerceIn(base.min, base.max) ?: base.invalid, base.size)
        }
    }
}

object FitActivityWriter {
    private val fileId = Layout(0, 0, 0 to ENUM, 1 to UINT16, 2 to UINT16, 3 to UINT32Z, 4 to UINT32)
    private val event = Layout(1, 21, 253 to UINT32, 0 to ENUM, 1 to ENUM)
    private val record = Layout(2, 20, 253 to UINT32, 5 to UINT32, 73 to UINT32, 78 to UINT32,
        9 to SINT16, 3 to UINT8, 4 to UINT8)
    private val lap = Layout(3, 19, 254 to UINT16, 253 to UINT32, 2 to UINT32, 7 to UINT32, 8 to UINT32,
        9 to UINT32, 11 to UINT16, 15 to UINT8, 16 to UINT8, 21 to UINT16, 22 to UINT16,
        24 to ENUM, 25 to ENUM, 39 to ENUM, 110 to UINT32, 111 to UINT32)
    private val session = Layout(4, 18, 253 to UINT32, 2 to UINT32, 5 to ENUM, 6 to ENUM, 7 to UINT32,
        8 to UINT32, 9 to UINT32, 11 to UINT16, 16 to UINT8, 17 to UINT8, 22 to UINT16, 23 to UINT16,
        25 to UINT16, 26 to UINT16, 124 to UINT32, 125 to UINT32)
    private val activity = Layout(5, 34, 253 to UINT32, 0 to UINT32, 1 to UINT16, 2 to ENUM, 3 to ENUM, 4 to ENUM)

    fun write(file: File, workout: WorkoutResult) {
        val bytes = encode(workout)
        file.outputStream().use { it.write(bytes); it.fd.sync() }
    }

    fun encode(workout: WorkoutResult): ByteArray {
        val data = ByteArrayOutputStream()
        val start = fitTime(workout.startEpochMs / 1000)
        val end = fitTime(workout.endEpochMs / 1000)
        fileId.define(data)
        fileId.emit(data, 4, 255, 1, 1, start)

        event.define(data)
        record.define(data)
        var nextEvent = 0
        for (index in 0..workout.samples.size) {
            while (workout.timerEvents.getOrNull(nextEvent)?.recordsBefore == index) {
                val timer = workout.timerEvents[nextEvent++]
                val type = when (timer.type) {
                    TimerEventType.START -> 0
                    TimerEventType.STOP -> 1
                    TimerEventType.STOP_ALL -> 4
                }
                event.emit(data, fitTime(timer.timestampEpochSec), 0, type)
            }
            workout.samples.getOrNull(index)?.let {
                record.emit(data, fitTime(it.timestampEpochSec), it.distanceM * 100, it.speedMs?.times(1000),
                    (it.altitudeM + 500) * 5, it.inclinePct?.times(100), it.heartRateBpm, it.cadenceSpm?.div(2))
            }
        }
        check(nextEvent == workout.timerEvents.size)

        lap.define(data)
        for ((i, split) in workout.laps.withIndex()) {
            val stats = stats(workout.samples.subList(split.firstSampleIndex, split.firstSampleIndex + split.sampleCount))
            val trigger = when (split.trigger) {
                LapTrigger.MANUAL -> 0
                LapTrigger.DISTANCE -> 2
                LapTrigger.SESSION_END -> 7
            }
            lap.emit(data, i, fitTime(split.endEpochMs / 1000), fitTime(split.startEpochMs / 1000),
                split.endEpochMs - split.startEpochMs, split.timerMs, split.distanceM * 100, split.caloriesKcal,
                stats.avgHr, stats.maxHr, split.totalAscentM, split.totalDescentM, trigger, 1, 1,
                avgSpeedRaw(split.distanceM, split.timerMs), stats.maxSpeedRaw)
        }
        val stats = stats(workout.samples)
        session.define(data)
        session.emit(data, end, start, 1, 1, workout.endEpochMs - workout.startEpochMs, workout.timerMs,
            workout.distanceM * 100, workout.caloriesKcal, stats.avgHr, stats.maxHr, workout.totalAscentM,
            workout.totalDescentM, 0, workout.laps.size, avgSpeedRaw(workout.distanceM, workout.timerMs), stats.maxSpeedRaw)
        activity.define(data)
        activity.emit(data, end, workout.timerMs, 1, 0, 26, 1)

        val output = ByteArrayOutputStream(16 + data.size())
        output.write(14)
        output.write(0x20)
        output.little(21_126, 2)
        output.little(data.size().toLong(), 4)
        output.write(".FIT".toByteArray(Charsets.US_ASCII))
        output.little(crc16(output.toByteArray(), 12).toLong(), 2)
        data.writeTo(output)
        output.little(crc16(output.toByteArray(), output.size()).toLong(), 2)
        return output.toByteArray()
    }

    private data class Stats(val avgHr: Double?, val maxHr: Int?, val maxSpeedRaw: Double?)

    private fun stats(samples: List<WorkoutSample>): Stats {
        val hr = samples.mapNotNull { it.heartRateBpm }
        val speed = samples.mapNotNull { it.speedMs }.maxOrNull()
        return Stats(hr.takeIf { it.isNotEmpty() }?.average(), hr.maxOrNull(), speed?.times(1000))
    }

    private fun avgSpeedRaw(meters: Double, millis: Long): Double? =
        if (millis > 0) meters * 1_000_000 / millis else null
}
