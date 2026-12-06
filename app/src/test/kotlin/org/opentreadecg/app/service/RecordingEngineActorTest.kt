package org.opentreadecg.app.service

import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.opentreadecg.app.ble.polar.EcgBatch
import org.opentreadecg.app.ble.polar.EcgRingBuffer
import org.opentreadecg.app.ble.polar.H10Status
import org.opentreadecg.app.ble.polar.HrPacket
import org.opentreadecg.app.data.SessionRepository
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.model.SessionMetadata
import org.opentreadecg.core.ecg.EcgCsvValidator
import org.opentreadecg.core.export.ExportTargetType
import org.opentreadecg.core.fit.FitSummaryReader
import org.opentreadecg.core.fit.ParsedFitSummary
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.workout.HrZone
import org.opentreadecg.core.workout.HrZoneConfig
import org.opentreadecg.core.workout.WorkoutState

private const val START_MS = 1_773_568_800_000L
private const val SECOND_NS = 1_000_000_000L

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingEngineActorTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Drives the actor with synthetic sensors, one second at a time. */
    private inner class Rig(scope: TestScope) {
        var nowNs = 50 * SECOND_NS
        private var sensorNs = 800_000_000L * SECOND_NS
        private var odometer = 1_000
        private val clock = object : RecordingClock {
            override fun wallClockMs() = START_MS + (nowNs - 50 * SECOND_NS) / 1_000_000
            override fun monotonicNs() = nowNs
        }
        private val dispatcher = UnconfinedTestDispatcher(scope.testScheduler)
        val repository = SessionRepository(folder.root, dispatcher)
        val ring = EcgRingBuffer()
        val actor = RecordingEngineActor(scope.backgroundScope, repository, ring, clock, dispatcher, autoTick = false)
        val state get() = actor.state.value

        suspend fun start(mode: RecordingMode, autoLapM: Double? = 1000.0): SessionMetadata? =
            actor.start(RecordingConfig(mode, autoLapM, HrZoneConfig(140, 165)))

        fun ecgSecond() {
            val sensors = LongArray(130) { sensorNs + it * SECOND_NS / 130 }
            sensorNs += SECOND_NS
            val voltages = IntArray(130) { (500 * sin(it / 8.0)).roundToInt() }
            actor.submit(RecordingCommand.Ecg(EcgBatch(sensors, voltages, nowNs)))
        }

        fun heartRate(bpm: Int, vararg rrs: Int) =
            actor.submit(RecordingCommand.HeartRate(HrPacket(bpm, rrs.toList(), emptyList(), nowNs)))

        fun treadmill(metersPerSecond: Int, gripHr: Int? = null) {
            odometer += metersPerSecond
            val reading = FtmsTreadmillReading(
                speedKmh = metersPerSecond * 3.6,
                totalDistanceM = odometer,
                inclinePct = 1.0,
                treadmillGripHrBpm = gripHr,
            )
            actor.submit(RecordingCommand.Ftms(reading, nowNs))
        }

        fun tick() = actor.submit(RecordingCommand.Tick(nowNs))

        fun seconds(count: Int, each: () -> Unit) = repeat(count) {
            nowNs += SECOND_NS
            each()
            tick()
        }

        fun csv(session: SessionMetadata): List<File> = files(session, ExportTargetType.ECG_CSV)
        fun fit(session: SessionMetadata): ParsedFitSummary =
            FitSummaryReader.read(files(session, ExportTargetType.WORKOUT_FIT).single())

        private fun files(session: SessionMetadata, type: ExportTargetType) =
            session.artifacts.filter { it.export.targetType == type }.map { File(folder.root, it.relativePath) }
    }

    private fun rigTest(block: suspend Rig.() -> Unit) = runTest { Rig(this).block() }

    @Test
    fun h10OnlyWritesValidCsvAndNoFit() = rigTest {
        val started = start(RecordingMode.H10_ONLY)!!
        seconds(5) {
            heartRate(60, 1024)
            ecgSecond()
            treadmill(3)
        }
        actor.addMarker("supine, \"rest\"\nnow")
        seconds(5) {
            heartRate(62, 980, 1000)
            ecgSecond()
        }
        assertEquals(15, state.rrCount)
        assertEquals(62, state.heartRateBpm)
        assertEquals(1300L, state.ecgSampleCount)
        assertEquals(780, ring.copyLatestInto(FloatArray(780)).count)

        val finished = actor.finish().await()!!
        assertEquals(started.sessionId, finished.sessionId)
        assertEquals(1300L, finished.sampleCount)
        assertEquals(10_000L, finished.timerMs)
        assertEquals(0.0, finished.distanceM, 0.0)
        assertEquals(61, finished.avgHrBpm)
        assertEquals(62, finished.maxHrBpm)
        assertEquals(listOf("supine, \"rest\" now"), finished.markers.map { it.text })
        assertTrue(finished.artifacts.all { it.export.targetType == ExportTargetType.ECG_CSV })
        assertEquals(1300L, EcgCsvValidator.validate(csv(finished)).sampleCount)
        val text = csv(finished).single().readText()
        assertTrue(text.contains(",\"supine, \"\"rest\"\" now\"\n"))
        assertTrue(text.contains(",60,1000.00,"))
        assertEquals(finished, state.lastFinishedSession)
        assertEquals(WorkoutState.FINISHED, state.workoutState)
        assertNull(state.activeSessionId)
    }

    @Test
    fun combinedModeWritesBothAndGripHeartRateNeverReplacesPolar() = rigTest {
        start(RecordingMode.H10_AND_TREADMILL)
        seconds(20) {
            heartRate(150, 410)
            ecgSecond()
            treadmill(3, gripHr = 88)
        }
        assertEquals(150, state.heartRateBpm)
        assertEquals(HrZone.Z2, state.hrZone)
        assertEquals(88, state.treadmillGripHrBpm)
        assertEquals(10.8, state.speedKmh!!, 1e-9)
        assertEquals(333.33, state.paceSecPerKm!!, 0.01)
        // The strap goes silent but the grip sensor keeps reporting.
        seconds(15) { treadmill(3, gripHr = 88) }
        assertNull(state.heartRateBpm)
        assertNull(state.hrZone)

        val finished = actor.finish().await()!!
        assertEquals(150, finished.avgHrBpm)
        assertEquals(150, finished.maxHrBpm)
        assertEquals(34 * 3.0, finished.distanceM, 0.0)
        assertEquals(2600L, EcgCsvValidator.validate(csv(finished)).sampleCount)
        val fit = fit(finished)
        assertEquals(35, fit.records.size)
        assertEquals(setOf(150L, null), fit.records.map { it.fields[3] }.toSet())
        assertNull(fit.records.last().fields[3])
    }

    @Test
    fun treadmillOnlyIgnoresH10AndAutoLaps() = rigTest {
        start(RecordingMode.TREADMILL_ONLY, autoLapM = 100.0)
        seconds(61) {
            heartRate(150, 400)
            ecgSecond()
            treadmill(5, gripHr = 90)
        }
        assertEquals(4, state.currentLapNumber)
        assertEquals(0.0, state.currentLapDistanceM, 0.0)
        assertNull(state.heartRateBpm)

        val finished = actor.finish().await()!!
        assertEquals(300.0, finished.distanceM, 0.0)
        assertEquals(0L, finished.sampleCount)
        assertNull(finished.avgHrBpm)
        assertEquals(listOf(ExportTargetType.WORKOUT_FIT), finished.artifacts.map { it.export.targetType })
        val fit = fit(finished)
        assertEquals(listOf(2L, 2L, 2L), fit.laps.map { it.fields[24] })
        assertTrue(fit.records.all { it.fields[3] == null })
    }

    @Test
    fun pauseFreezesWorkoutButKeepsEcgContinuous() = rigTest {
        start(RecordingMode.H10_AND_TREADMILL)
        seconds(11) { ecgSecond(); treadmill(3) }
        actor.pause()
        assertEquals(WorkoutState.PAUSED, state.workoutState)
        actor.manualLap() // ignored while paused
        seconds(30) { ecgSecond(); treadmill(3) }
        assertEquals(30.0, state.distanceM, 0.0)
        assertEquals(11_000L, state.timerMs)
        assertEquals(41_000L, state.elapsedMs)
        actor.resume()
        seconds(11) { ecgSecond(); treadmill(3) }
        actor.manualLap()
        assertEquals(2, state.currentLapNumber)
        seconds(5) { ecgSecond(); treadmill(3) }

        val finished = actor.finish().await()!!
        assertEquals(27_000L, finished.timerMs)
        assertEquals(75.0, finished.distanceM, 0.0)
        assertEquals(57 * 130L, finished.sampleCount)
        val fit = fit(finished)
        assertEquals(listOf(0L, 7L), fit.laps.map { it.fields[24] })
        assertEquals(listOf(0L, 1L, 0L, 4L), fit.messages.filter { it.globalNumber == 21 }.map { it.fields[1] })
        assertEquals(27, fit.records.size)
    }

    @Test
    fun lateEventsAfterFinishAreIgnored() = rigTest {
        start(RecordingMode.H10_AND_TREADMILL)
        seconds(5) { heartRate(120, 500); ecgSecond(); treadmill(3) }
        val finished = actor.finish().await()!!
        val contents = finished.artifacts.map { File(folder.root, it.relativePath).readBytes() }
        val sessionFiles = folder.root.walkTopDown().filter { it.isFile }.map { it.path to it.length() }.toSet()

        seconds(5) { heartRate(180, 333); ecgSecond(); treadmill(3) }
        actor.addMarker("late")
        actor.pause()
        actor.resume()
        actor.manualLap()
        actor.submit(RecordingCommand.FtmsStateChanged(BleConnectionState.DISCONNECTED, nowNs))
        assertNull(actor.finish().await())

        assertEquals(finished, repository.session(finished.sessionId))
        assertEquals(sessionFiles, folder.root.walkTopDown().filter { it.isFile }.map { it.path to it.length() }.toSet())
        finished.artifacts.zip(contents).forEach { (artifact, bytes) ->
            assertArrayEquals(bytes, File(folder.root, artifact.relativePath).readBytes())
        }
        assertEquals(WorkoutState.FINISHED, state.workoutState)
        assertEquals(12.0, state.distanceM, 0.0)
        assertEquals(650L, state.ecgSampleCount)
    }

    @Test
    fun consecutiveSessionsAreIndependent() = rigTest {
        val first = start(RecordingMode.TREADMILL_ONLY)!!
        assertNull("A second start is rejected", start(RecordingMode.H10_ONLY))
        seconds(5) { treadmill(3) }
        actor.finish().await()
        actor.dismissFinished()
        assertEquals(WorkoutState.IDLE, state.workoutState)
        assertNull(state.lastFinishedSession)

        val second = start(RecordingMode.TREADMILL_ONLY)!!
        assertNotEquals(first.sessionId, second.sessionId)
        assertEquals(0.0, state.distanceM, 0.0)
        seconds(3) { treadmill(3) }
        assertEquals(6.0, actor.finish().await()!!.distanceM, 0.0)
        assertEquals(listOf(second.sessionId, first.sessionId), repository.history.value.map { it.sessionId })
    }

    @Test
    fun treadmillReconnectDoesNotInventDistance() = rigTest {
        actor.submit(RecordingCommand.FtmsStateChanged(BleConnectionState.CONNECTED, nowNs))
        start(RecordingMode.TREADMILL_ONLY)
        seconds(5) { treadmill(3) }
        actor.submit(RecordingCommand.FtmsStateChanged(BleConnectionState.RECONNECTING, nowNs))
        assertNull(state.speedKmh)
        actor.submit(RecordingCommand.FtmsStateChanged(BleConnectionState.CONNECTED, nowNs))
        treadmill(40)
        seconds(2) { treadmill(3) }
        assertEquals(18.0, actor.finish().await()!!.distanceM, 0.0)
    }

    @Test
    fun crashMidRecordingIsRecoveredToTheSameWorkout() = rigTest {
        val started = start(RecordingMode.H10_AND_TREADMILL)!!
        seconds(30) { heartRate(130, 460); ecgSecond(); treadmill(3) }
        actor.pause()
        seconds(5) { ecgSecond() }
        actor.resume()
        seconds(30) { heartRate(140, 430); ecgSecond(); treadmill(3) }
        val live = state

        // No finish: copy the files as a killed process would leave them.
        val crashed = folder.newFolder("crashed")
        File(folder.root, "sessions").copyRecursively(File(crashed, "sessions"))
        val recovered = SessionRepository(crashed).recoverInterruptedSessions().single()
        assertEquals(started.sessionId, recovered.sessionId)
        assertEquals(live.distanceM, recovered.distanceM, 0.0)
        assertEquals(live.timerMs, recovered.timerMs)
        assertEquals(live.totalAscentM, recovered.totalAscentM, 0.0)
        val parts = recovered.artifacts.filter { it.export.targetType == ExportTargetType.ECG_CSV }
            .map { File(crashed, it.relativePath) }
        val samples = EcgCsvValidator.validate(parts).sampleCount
        assertEquals(samples, recovered.sampleCount)
        assertTrue("At most 10 s of ECG may be lost, kept $samples", samples >= 55 * 130)
        assertNotNull(actor.finish().await())
    }

    @Test
    fun sensorStatusIsVisibleWhileIdle() = rigTest {
        val status = H10Status(BleConnectionState.CONNECTED, 87, contactStatus = true, contactSupported = true, signalFresh = true)
        actor.submit(RecordingCommand.H10StatusChanged(status, nowNs))
        heartRate(58, 1050)
        assertEquals(58, state.heartRateBpm)
        assertEquals(87, state.h10BatteryPct)
        assertTrue(state.h10SignalFresh && state.h10ContactStatus == true)
        assertEquals(0, state.rrCount)
        actor.submit(RecordingCommand.H10StatusChanged(H10Status(), nowNs))
        assertNull(state.heartRateBpm)
        assertFalse(File(folder.root, "sessions").exists())
    }

    @Test
    fun markerPreservesTapTimeWhenSensorEventEnqueuedAhead() = rigTest {
        val started = start(RecordingMode.H10_AND_TREADMILL)!!
        val startMs = started.startEpochMs
        val markerMono = nowNs + 2_000_000_000L
        val laterSensorMono = nowNs + 5_000_000_000L
        // Sensor event at t+5s arrives in actor queue BEFORE marker tapped at t+2s
        actor.submit(RecordingCommand.Ftms(FtmsTreadmillReading(speedKmh = 9.0, totalDistanceM = 10), laterSensorMono))
        actor.submit(RecordingCommand.AddMarker("supine", markerMono))
        val finished = actor.finish().await()!!
        assertEquals(listOf(startMs + 2_000L), finished.markers.map { it.epochMs })
    }

    @Test
    fun preEcgHeartRatePacketsDoNotPileUpOnOpeningCsvRows() = rigTest {
        start(RecordingMode.H10_ONLY)!!
        // Three HR packets arrive during a 3-second PMD ECG startup delay before any ECG batch
        nowNs += SECOND_NS
        heartRate(80, 750, 760)
        nowNs += SECOND_NS
        heartRate(82, 730, 740)
        nowNs += SECOND_NS
        heartRate(85, 700)
        // First ECG batch arrives 0.5 s after the latest HR packet
        nowNs += SECOND_NS / 2
        ecgSecond()
        val finished = actor.finish().await()!!
        val rows = csv(finished).single().readLines().drop(1)
        val rrRows = rows.map { it.split(",")[3] }.filter { it.isNotEmpty() }
        // Only the single fresh pre-ECG HR packet (700/1024 s -> 683.59 ms) should appear, not all 5!
        assertEquals(1, rrRows.size)
    }

    @Test
    fun markersAreSanitizedAndBounded() {
        assertNull(RecordingEngineActor.sanitizeMarker(" \n\t "))
        assertEquals("a b", RecordingEngineActor.sanitizeMarker("a\tb"))
        assertEquals(199, RecordingEngineActor.sanitizeMarker("x".repeat(199) + "😀")!!.length)
    }
}
