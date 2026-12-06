package org.opentreadecg.core

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.workout.*
import org.opentreadecg.core.workout.WorkoutJournalEvent.*

class WorkoutTest {
    private val engine = WorkoutSessionEngine().apply { start(0) }
    private fun reading(sec: Int, distance: Int?, incline: Double = 0.0, energy: Int? = null, rate: Int? = null) {
        engine.onFtmsReading(FtmsTreadmillReading(speedKmh = 7.2, totalDistanceM = distance, inclinePct = incline,
            totalEnergyKcal = energy, energyPerMinKcal = rate, treadmillGripHrBpm = 193), sec * 1000L)
    }

    @Test fun speedFallbackYieldsToMachineCounterAndNeverReturns() {
        reading(0, null)
        reading(2, null)
        assertEquals(4.0, engine.distanceM)
        reading(3, 500)
        reading(4, 550)
        reading(5, null)
        reading(6, 601) // jump of 51 rejected and next delta starts here
        reading(7, 603)
        reading(8, 3)
        reading(9, 5)
        engine.onFtmsDisconnected()
        reading(10, null)
        reading(11, 35)
        reading(12, 42)
        assertEquals(65.0, engine.distanceM)
    }

    @Test fun ascentAndDescentUseSignedGrade() {
        reading(0, 100)
        reading(1, 150, 10.0)
        reading(2, 200, -20.0)
        assertEquals(-5.0, engine.currentAltitudeM)
        assertEquals(5.0, engine.totalAscentM)
        assertEquals(10.0, engine.totalDescentM)
    }

    @Test fun energyBaselineRateFallbackSentinelsAndReconnect() {
        reading(0, null, energy = 500)
        reading(1, null, energy = 505)
        reading(2, null, energy = 1)
        reading(3, null, energy = 3)
        reading(13, null, energy = 65535, rate = 6)
        reading(23, null, energy = null, rate = 255)
        reading(24, null, energy = 5) // two measured kcal include the one already estimated
        reading(25, null, energy = 6)
        engine.onFtmsDisconnected()
        reading(100, null, energy = 400)
        assertEquals(10.0, engine.caloriesKcal)
    }

    @Test fun pauseFreezesTimerAndDropsBothCountersOnResume() {
        reading(0, 100, energy = 10)
        reading(5, 125, energy = 13)
        engine.tick(5000)
        engine.pause(5000)
        reading(10, 150, energy = 16)
        assertNull(engine.tick(20_000))
        assertEquals(5000L, engine.timerMs(20_000))
        engine.resume(25_000)
        reading(25, 250, energy = 20)
        reading(30, 275, energy = 24)
        val r = engine.finish(30_000)
        assertEquals(50.0, r.distanceM)
        assertEquals(7.0, r.caloriesKcal)
        assertEquals(10_000L, r.timerMs)
        assertEquals(listOf(TimerEventType.START, TimerEventType.STOP, TimerEventType.START, TimerEventType.STOP_ALL),
            r.timerEvents.map { it.type })
        assertEquals(listOf(0L, 5L, 25L, 30L), r.timerEvents.map { it.timestampEpochSec })
    }

    @Test fun hrComesOnlyFromPolarAndExpiresAfterTenSeconds() {
        reading(0, 0)
        assertEquals(193, engine.latestFtms?.treadmillGripHrBpm)
        engine.onPolarHeartRate(29, 0)
        assertNull(engine.tick(0)!!.heartRateBpm)
        engine.onPolarHeartRate(150, 1000)
        engine.onPolarHeartRate(241, 2000)
        assertEquals(HrZone.Z2, engine.tick(11_000)!!.hrZone)
        assertNull(engine.tick(12_000)!!.heartRateBpm)
    }

    @Test fun thresholdsIncludeTheirLowerBoundary() {
        val z = HrZoneConfig(140, 165)
        assertEquals(listOf(HrZone.Z1, HrZone.Z2, HrZone.Z2, HrZone.Z3),
            listOf(139, 140, 164, 165).map(z::zone))
        for ((a, b) in listOf(29 to 165, 165 to 165, 166 to 165, 140 to 231))
            assertThrows(IllegalArgumentException::class.java) { HrZoneConfig(a, b) }
    }

    @Test fun manualLapRestartsAutoLapDistance() {
        for (i in 0..49) {
            reading(i, i * 50)
            if (i == 27) engine.triggerManualLap(i * 1000L)
        }
        val laps = engine.finish(50_000).laps
        assertEquals(listOf(1000.0, 350.0, 1000.0, 100.0), laps.map { it.distanceM })
        assertEquals(listOf(LapTrigger.DISTANCE, LapTrigger.MANUAL, LapTrigger.DISTANCE, LapTrigger.SESSION_END),
            laps.map { it.trigger })
    }

    @Test fun autoLapCanBeDisabledAndTicksAreAtMostOnePerSecond() {
        val e = WorkoutSessionEngine(autoLapDistanceM = null)
        e.start(0)
        for (i in 0..30) {
            e.onFtmsReading(FtmsTreadmillReading(totalDistanceM = 50 * i), i * 1000L)
            assertNotNull(e.tick(i * 1000L))
            assertNull(e.tick(i * 1000L + 500))
        }
        val r = e.finish(31_000)
        assertEquals(31, r.samples.size)
        assertEquals(1500.0, r.laps.single().distanceM)
        assertEquals(LapTrigger.SESSION_END, r.laps.single().trigger)
    }

    @Test fun emptyPausedWorkoutStillHasFinalLap() {
        engine.pause(1000)
        val result = engine.finish(3000)
        assertEquals(1000L, result.laps.single().timerMs)
        assertEquals(LapTrigger.SESSION_END, result.laps.single().trigger)
        assertEquals(WorkoutState.FINISHED, engine.state)
        assertFalse(engine.resume(4000))
    }

    @Test fun silenceExpiresFtmsCapsFallbackDtAndPreservesSplitIncline() {
        val e = WorkoutSessionEngine().apply { start(0) }
        // Alternating complete packets: incline packet then distance packet
        e.onFtmsReading(FtmsTreadmillReading(speedKmh = 10.8, inclinePct = 10.0), 1000)
        e.onFtmsReading(FtmsTreadmillReading(speedKmh = 10.8, totalDistanceM = 100), 2000)
        e.onFtmsReading(FtmsTreadmillReading(speedKmh = 10.8, totalDistanceM = 140), 3000)
        assertEquals(4.0, e.totalAscentM, 1e-6)
        assertEquals(10.0, e.tick(3000)!!.inclinePct)

        // Silence for 10 minutes: tick must expire speed & incline, and speed fallback caps dt
        val staleTick = e.tick(600_000)!!
        assertNull(staleTick.speedMs)
        assertNull(staleTick.inclinePct)

        val fallbackEngine = WorkoutSessionEngine().apply { start(0) }
        fallbackEngine.onFtmsReading(FtmsTreadmillReading(speedKmh = 10.8, energyPerMinKcal = 12), 1000)
        fallbackEngine.onFtmsReading(FtmsTreadmillReading(speedKmh = 10.8, energyPerMinKcal = 12), 601_000)
        // dt capped at 5 s -> 3 m/s * 5 s = 15 m, 12 kcal/min * 5/60 = 1 kcal
        assertEquals(15.0, fallbackEngine.distanceM, 1e-6)
        assertEquals(1.0, fallbackEngine.caloriesKcal, 1e-6)
    }

    @Test fun energyJumpGuardBlocksCounterSpikeAndIdleHrIgnoredForReplayParity() {
        val e = WorkoutSessionEngine()
        e.onPolarHeartRate(120, 0) // ignored while IDLE
        e.start(1000)
        assertNull(e.tick(1000)!!.heartRateBpm)
        e.onFtmsReading(FtmsTreadmillReading(totalEnergyKcal = 500), 1000)
        e.onFtmsReading(FtmsTreadmillReading(totalEnergyKcal = 0), 2000)
        e.onFtmsReading(FtmsTreadmillReading(totalEnergyKcal = 500), 3000) // implausible +500 kcal in 1 s
        assertEquals(0.0, e.caloriesKcal, 1e-6)
    }

    @Test fun manualLapAtFinishSkipsEmptyTrailingLapAndReplaySurvivesInvalidTransitions() {
        val e = WorkoutSessionEngine().apply { start(0) }
        e.onFtmsReading(FtmsTreadmillReading(totalDistanceM = 0), 0)
        e.onFtmsReading(FtmsTreadmillReading(totalDistanceM = 200), 5000)
        assertTrue(e.triggerManualLap(5000))
        val res = e.finish(5000)
        assertEquals(1, res.laps.size)
        assertEquals(LapTrigger.MANUAL, res.laps.single().trigger)

        val badJournal = sequenceOf(
            Start(0),
            Ftms(0, FtmsTreadmillReading(totalDistanceM = 0)),
            Ftms(5000, FtmsTreadmillReading(totalDistanceM = 40)),
            Pause(5000),
            ManualLap(6000), // invalid while paused — must not abort replay
            Finish(7000),
        )
        val replayed = replayWorkout(badJournal)
        assertEquals(40.0, replayed.distanceM)
        assertEquals(1, replayed.laps.size)

        val clock = SessionClock(startUtcMs = 1_700_000_000_000L, startMonotonicMs = 50_000L)
        assertEquals(1_700_000_005_000L, clock.nowEpochMs(55_000L))
    }

    @Test fun journalRoundTripReplaysLiveResultAndFinalizesInterruptedTail() {
        val a = FtmsTreadmillReading(speedKmh = 8.0, totalDistanceM = 100, totalEnergyKcal = 80)
        val b = a.copy(totalDistanceM = 120, totalEnergyKcal = 85)
        val c = a.copy(totalDistanceM = 180, totalEnergyKcal = 89)
        val events: List<WorkoutJournalEvent> = listOf(Start(0), Ftms(0, a), PolarHr(0, 149), Tick(0),
            Ftms(1000, b), Tick(1000), ManualLap(1000), Marker(1000, "lap"), Pause(1000), Resume(5000),
            Ftms(5000, b), Disconnected(6000), Ftms(7000, c), Tick(7000), Finish(7000))
        engine.onFtmsReading(a, 0)
        engine.onPolarHeartRate(149, 0)
        engine.tick(0)
        engine.onFtmsReading(b, 1000)
        engine.tick(1000)
        engine.triggerManualLap(1000)
        engine.addMarker("lap", 1000)
        engine.pause(1000)
        engine.resume(5000)
        engine.onFtmsReading(b, 5000)
        engine.onFtmsDisconnected()
        engine.onFtmsReading(c, 7000)
        engine.tick(7000)
        val expected = engine.finish(7000)
        val restored = events.map { Json.decodeFromString<WorkoutJournalEvent>(Json.encodeToString(it)) }
        assertEquals(expected, replayWorkout(restored.asSequence()))
        assertEquals(expected, replayWorkout(restored.dropLast(1).asSequence()))
    }
}
