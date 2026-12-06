package org.opentreadecg.core.workout

import org.opentreadecg.core.ftms.FtmsTreadmillReading

/** Single-writer engine. Supply readings, ticks and transitions in acquisition order. */
class WorkoutSessionEngine(
    val autoLapDistanceM: Double? = 1000.0,
    val hrZones: HrZoneConfig = HrZoneConfig(),
) {
    init { require(autoLapDistanceM == null || (autoLapDistanceM.isFinite() && autoLapDistanceM > 0)) }
    var state = WorkoutState.IDLE
        private set
    var distanceM = 0.0
        private set
    var caloriesKcal = 0.0
        private set
    var totalAscentM = 0.0
        private set
    var totalDescentM = 0.0
        private set
    val currentAltitudeM get() = totalAscentM - totalDescentM
    var latestFtms: FtmsTreadmillReading? = null
        private set
    private var seenOdometer = false
    private var previousDistance: Int? = null
    private var previousEnergy: Int? = null
    private var estimatedSinceEnergyCounter = 0.0
    private var lastReadingMs: Long? = null
    private var polarBpm: Int? = null
    private var polarTimeMs = 0L
    private var startMs = 0L
    private var segmentStartMs = 0L
    private var completedTimerMs = 0L
    private val samples = mutableListOf<WorkoutSample>()
    private val events = mutableListOf<TimerEvent>()
    private val laps = mutableListOf<WorkoutLap>()
    private val markers = mutableListOf<WorkoutMarker>()
    private var lapStartMs = 0L
    private var lapStartTimerMs = 0L
    private var lapStartDistance = 0.0
    private var lapStartEnergy = 0.0
    private var lapStartAscent = 0.0
    private var lapStartDescent = 0.0
    private var lapStartSample = 0

    fun start(nowEpochMs: Long) {
        check(state == WorkoutState.IDLE)
        startMs = nowEpochMs
        lapStartMs = nowEpochMs
        startSegment(nowEpochMs)
    }

    private fun startSegment(now: Long) {
        segmentStartMs = now
        state = WorkoutState.RECORDING
        events += TimerEvent(now / 1000, TimerEventType.START, samples.size)
    }

    fun onFtmsDisconnected() {
        previousDistance = null
        previousEnergy = null
        estimatedSinceEnergyCounter = 0.0
        lastReadingMs = null
        latestFtms = null
    }

    fun onFtmsReading(reading: FtmsTreadmillReading, nowEpochMs: Long) {
        if (state != WorkoutState.RECORDING || reading.moreData) return
        val dt = lastReadingMs?.let { (nowEpochMs - it).coerceAtLeast(0) / 1000.0 } ?: 0.0
        lastReadingMs = nowEpochMs
        latestFtms = reading
        val raw = reading.totalDistanceM
        val delta = when {
            raw != null -> {
                val change = previousDistance?.let { raw - it } ?: 0
                previousDistance = raw
                seenOdometer = true
                if (change in 0..50) change.toDouble() else 0.0
            }
            !seenOdometer -> (reading.speedKmh ?: 0.0) / 3.6 * dt
            else -> 0.0
        }
        distanceM += delta
        val rise = delta * (reading.inclinePct ?: 0.0) / 100
        totalAscentM += rise.coerceAtLeast(0.0)
        totalDescentM += (-rise).coerceAtLeast(0.0)

        val energy = reading.totalEnergyKcal?.takeIf { it in 0..65534 }
        if (energy != null) {
            previousEnergy?.let {
                // A cumulative delta can include calories already estimated from intervening rate packets.
                caloriesKcal += (energy - it - estimatedSinceEnergyCounter).coerceAtLeast(0.0)
            }
            estimatedSinceEnergyCounter = 0.0
            previousEnergy = energy
        } else {
            reading.energyPerMinKcal?.takeIf { it in 0..254 }?.let {
                val estimate = it * dt / 60
                caloriesKcal += estimate
                estimatedSinceEnergyCounter += estimate
            }
        }
        if (autoLapDistanceM != null && distanceM - lapStartDistance >= autoLapDistanceM) {
            closeLap(nowEpochMs, LapTrigger.DISTANCE)
        }
    }

    fun onPolarHeartRate(bpm: Int, nowEpochMs: Long) {
        if (bpm in 30..240 && state != WorkoutState.FINISHED) {
            polarBpm = bpm
            polarTimeMs = nowEpochMs
        }
    }

    fun tick(nowEpochMs: Long): WorkoutSample? {
        if (state != WorkoutState.RECORDING) return null
        val second = nowEpochMs / 1000
        if (samples.lastOrNull()?.timestampEpochSec?.let { second <= it } == true) return null
        val bpm = polarBpm?.takeIf { nowEpochMs - polarTimeMs in 0..10_000 }
        return WorkoutSample(second, distanceM, latestFtms?.speedKmh?.div(3.6), currentAltitudeM,
            latestFtms?.inclinePct, bpm, bpm?.let(hrZones::zone)).also(samples::add)
    }

    fun pause(nowEpochMs: Long) {
        check(state == WorkoutState.RECORDING)
        completedTimerMs = timerMs(nowEpochMs)
        state = WorkoutState.PAUSED
        events += TimerEvent(nowEpochMs / 1000, TimerEventType.STOP, samples.size)
    }

    fun resume(nowEpochMs: Long) {
        check(state == WorkoutState.PAUSED)
        onFtmsDisconnected()
        startSegment(nowEpochMs)
    }

    fun timerMs(nowEpochMs: Long): Long = completedTimerMs +
        if (state == WorkoutState.RECORDING) (nowEpochMs - segmentStartMs).coerceAtLeast(0) else 0L

    fun triggerManualLap(nowEpochMs: Long) {
        check(state == WorkoutState.RECORDING)
        closeLap(nowEpochMs, LapTrigger.MANUAL)
    }

    fun addMarker(text: String, nowEpochMs: Long) {
        check(state == WorkoutState.RECORDING || state == WorkoutState.PAUSED)
        markers += WorkoutMarker(nowEpochMs, text)
    }

    private fun closeLap(now: Long, trigger: LapTrigger) {
        val timer = timerMs(now)
        laps += WorkoutLap(trigger, lapStartMs, now, timer - lapStartTimerMs, distanceM - lapStartDistance,
            caloriesKcal - lapStartEnergy, totalAscentM - lapStartAscent, totalDescentM - lapStartDescent,
            lapStartSample, samples.size - lapStartSample)
        lapStartMs = now
        lapStartTimerMs = timer
        lapStartDistance = distanceM
        lapStartEnergy = caloriesKcal
        lapStartAscent = totalAscentM
        lapStartDescent = totalDescentM
        lapStartSample = samples.size
    }

    fun finish(nowEpochMs: Long): WorkoutResult {
        check(state == WorkoutState.RECORDING || state == WorkoutState.PAUSED)
        closeLap(nowEpochMs, LapTrigger.SESSION_END)
        completedTimerMs = timerMs(nowEpochMs)
        state = WorkoutState.FINISHED
        events += TimerEvent(nowEpochMs / 1000, TimerEventType.STOP_ALL, samples.size)
        return WorkoutResult(startMs, nowEpochMs, completedTimerMs, distanceM, caloriesKcal, totalAscentM,
            totalDescentM, samples.toList(), laps.toList(), events.toList(), markers.toList())
    }
}
