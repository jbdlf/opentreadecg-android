package org.opentreadecg.core.cli

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import org.opentreadecg.core.ecg.EcgCsvWriter
import org.opentreadecg.core.fit.FitActivityWriter
import org.opentreadecg.core.ftms.FtmsTreadmillParser
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.WorkoutSessionEngine

private val start = Instant.parse("2026-03-15T10:00:00Z")

fun main(args: Array<String>) {
    require(args.size == 1) { "Expected fixture output directory" }
    val destination = File(args.single()).toPath()
    Files.createDirectories(destination)
    val staging = Files.createTempDirectory(destination, ".synthetic-").toFile()
    try {
        syntheticEcg(staging)
        syntheticWorkout(File(staging, "synthetic_workout.fit"))
        for (file in staging.listFiles().orEmpty()) {
            Files.move(file.toPath(), destination.resolve(file.name), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        staging.deleteRecursively()
    }
}

private fun syntheticEcg(dir: File) {
    val hz = 130
    val writer = EcgCsvWriter(dir, "synthetic_ecg", maxPartBytes = 80_000)
    val markerAtSecond = mapOf(0 to "supine", 7 to "standing", 14 to "effort_start",
        26 to "effort_end", 30 to "rest, seated")
    var peak = hz / 2
    var previousPeak = peak - 120
    fun pulse(t: Double, center: Double, width: Double): Double {
        val z = (t - center) / width
        return exp(-0.5 * z * z)
    }
    for (i in 0 until 35 * hz) {
        val seconds = i.toDouble() / hz
        val stamp = start.epochSecond * 1_000_000_000L + i * 1_000_000_000L / hz
        if (i % hz == 0) markerAtSecond[i / hz]?.let { writer.addMarker(stamp, it) }
        if (i == peak) {
            val interval = (peak - previousPeak).toDouble() / hz
            writer.onHeartRate((60 / interval).roundToInt(), listOf((interval * 1024).roundToInt()))
        }
        val t = (i - peak).toDouble() / hz
        val respiration = sin(2 * PI * seconds * 0.24)
        val mv = 0.025 * respiration + 0.12 * pulse(t, -0.17, 0.032) - 0.14 * pulse(t, -0.025, 0.009) +
            (1 + 0.06 * respiration) * pulse(t, 0.0, 0.011) - 0.22 * pulse(t, 0.026, 0.012) +
            0.23 * pulse(t, 0.24, 0.050)
        writer.writeSample(stamp, (1000 * mv).roundToInt())
        if (i - peak == hz * 2 / 5) {
            previousPeak = peak
            peak += ((60.0 / 65 + 0.027 * respiration) * hz).roundToInt()
        }
    }
    check(writer.close().parts.size == 2)
}

private fun syntheticWorkout(file: File) {
    val parser = FtmsTreadmillParser(InclineScaleProfile.MatrixVision15Pct)
    val engine = WorkoutSessionEngine()
    val startMs = start.toEpochMilli()
    engine.start(startMs)
    // Machine counters already contain a warm-up before recording starts.
    fun record(activeSec: Int, wallSec: Int, afterPause: Boolean) {
        val distance = 350 + activeSec * 5 / 2 + if (afterPause) 40 else 0
        val rawIncline = when (activeSec) {
            in 80..400 -> 300
            in 520..800 -> -200
            else -> 0
        }
        val packet = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN)
        packet.putShort(0x18c).putShort(900).putShort(distance.toShort()).put((distance ushr 16).toByte())
        packet.putShort(rawIncline.toShort()).putShort(0)
        packet.putShort((30 + activeSec / 7).toShort()).putShort(510).put(8).put(190.toByte())
        val now = startMs + wallSec * 1000L
        engine.onFtmsReading(checkNotNull(parser.parse(packet.array())), now)
        engine.onPolarHeartRate(115 + (15 * sin(activeSec / 130.0)).roundToInt(), now)
        engine.tick(now)
    }
    for (sec in 0..460) record(sec, sec, false)
    engine.triggerManualLap(startMs + 460_000)
    engine.pause(startMs + 460_000)
    engine.resume(startMs + 480_000)
    for (sec in 460..880) record(sec, sec + 20, true)
    val result = engine.finish(startMs + 900_000)
    check(result.distanceM == 2200.0 && result.timerMs == 880_000L)
    FitActivityWriter.write(file, result)
}
