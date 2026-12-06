package org.opentreadecg.core.workout

import org.opentreadecg.core.ftms.FtmsTreadmillReading

/** Single-writer engine. Supply readings, ticks and transitions in acquisition order. */
class WorkoutSessionEngine(
    val autoLapDistanceM: Double? = 1000.0,
    val hrZones: HrZoneConfig = HrZoneConfig(),
    val ftmsStaleMs: Long = 5_000L,
    val maxFallbackDtSec: Double = 5.0,
) {
    init {
        require(autoLapDistanceM == null || (autoLapDistanceM.isFinite() && autoLapDistanceM > 0))
        require(ftmsStaleMs > 0)
        require(maxFallbackDtSec.isFinite() && maxFallbackDtSec > 0)
    }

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
    private var lastEnergyMs: Long? = null
    private var estimatedSinceEnergyCounter = 0.0
    private var lastReadingMs: Long? = null
    private var lastSpeedMs: Double? = null
    private var lastSpeedTimeMs = 0L
    private var lastInclinePct: Double? = null
    private var lastInclineTimeMs = 0L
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
        lastEnergyMs = null
        estimatedSinceEnergyCounter = 0.0
        lastReadingMs = null
        lastSpeedMs = null
        lastInclinePct = null
        latestFtms = null
    }

    fun onFtmsReading(reading: FtmsTreadmillReading, nowEpochMs: Long) {
        if (state != WorkoutState.RECORDING || reading.moreData) return
        val rawDtSec = lastReadingMs?.let { (nowEpochMs - it).coerceAtLeast(0L) / 1000.0 } ?: 0.0
        val fallbackDtSec = rawDtSec.coerceAtMost(maxFallbackDtSec)
        lastReadingMs = nowEpochMs
        latestFtms = reading

        reading.speedKmh?.let {
            lastSpeedMs = it / 3.6
            lastSpeedTimeMs = nowEpochMs
        }
        reading.inclinePct?.let {
            lastInclinePct = it
            lastInclineTimeMs = nowEpochMs
        }

        val activeSpeedMs = reading.speedKmh?.div(3.6)
            ?: lastSpeedMs?.takeIf { nowEpochMs - lastSpeedTimeMs in 0..ftmsStaleMs }
            ?: 0.0
        val activeInclinePct = reading.inclinePct
            ?: lastInclinePct?.takeIf { nowEpochMs - lastInclineTimeMs in 0..ftmsStaleMs }
            ?: 0.0

        val raw = reading.totalDistanceM
        val delta = when {
            raw != null -> {
                val change = previousDistance?.let { raw - it } ?: 0
                previousDistance = raw
                seenOdometer = true
                if (change in 0..50) change.toDouble() else 0.0
            }
            !seenOdometer -> activeSpeedMs * fallbackDtSec
            else -> 0.0
        }
        distanceM += delta
        val rise = delta * activeInclinePct / 100.0
        totalAscentM += rise.coerceAtLeast(0.0)
        totalDescentM += (-rise).coerceAtLeast(0.0)

        val energy = reading.totalEnergyKcal?.takeIf { it in 0..65534 }
        if (energy != null) {
            val prev = previousEnergy
            if (prev != null) {
                val energyDtSec = lastEnergyMs?.let { (nowEpochMs - it).coerceAtLeast(0L) / 1000.0 } ?: 1.0
                val maxPlausibleDelta = maxOf(5.0, energyDtSec * 1.5)
                val deltaKcal = (energy - prev).toDouble()
                if (deltaKcal in 0.0..maxPlausibleDelta) {
                    caloriesKcal += (deltaKcal - estimatedSinceEnergyCounter).coerceAtLeast(0.0)
                }
            }
            estimatedSinceEnergyCounter = 0.0
            previousEnergy = energy
            lastEnergyMs = nowEpochMs
        } else {
            reading.energyPerMinKcal?.takeIf { it in 0..254 }?.let {
                val estimate = it * fallbackDtSec / 60.0
                caloriesKcal += estimate
                estimatedSinceEnergyCounter += estimate
            }
        }
        if (autoLapDistanceM != null && distanceM - lapStartDistance >= autoLapDistanceM) {
            closeLap(nowEpochMs, LapTrigger.DISTANCE)
        }
    }

    fun onPolarHeartRate(bpm: Int, nowEpochMs: Long) {
        if (bpm in 30..240 && (state == WorkoutState.RECORDING || state == WorkoutState.PAUSED)) {
            polarBpm = bpm
            polarTimeMs = nowEpochMs
        }
    }

    fun tick(nowEpochMs: Long): WorkoutSample? {
        if (state != WorkoutState.RECORDING) return null
        val second = nowEpochMs / 1000
        if (samples.lastOrNull()?.timestampEpochSec?.let { second <= it } == true) return null
        val bpm = polarBpm?.takeIf { nowEpochMs - polarTimeMs in 0..10_000 }
        val freshSpeed = lastSpeedMs?.takeIf { nowEpochMs - lastSpeedTimeMs in 0..ftmsStaleMs }
        val freshIncline = lastInclinePct?.takeIf { nowEpochMs - lastInclineTimeMs in 0..ftmsStaleMs }
        return WorkoutSample(
            timestampEpochSec = second,
            distanceM = distanceM,
            speedMs = freshSpeed,
            altitudeM = currentAltitudeM,
            inclinePct = freshIncline,
            heartRateBpm = bpm,
            hrZone = bpm?.let(hrZones::zone),
        ).also(samples::add)
    }

    fun pause(nowEpochMs: Long): Boolean {
        if (state != WorkoutState.RECORDING) return false
        completedTimerMs = timerMs(nowEpochMs)
        state = WorkoutState.PAUSED
        events += TimerEvent(nowEpochMs / 1000, TimerEventType.STOP, samples.size)
        return true
    }

    fun resume(nowEpochMs: Long): Boolean {
        if (state != WorkoutState.PAUSED) return false
        onFtmsDisconnected()
        startSegment(nowEpochMs)
        return true
    }

    fun timerMs(nowEpochMs: Long): Long = completedTimerMs +
        if (state == WorkoutState.RECORDING) (nowEpochMs - segmentStartMs).coerceAtLeast(0) else 0L

    fun triggerManualLap(nowEpochMs: Long): Boolean {
        if (state != WorkoutState.RECORDING) return false
        closeLap(nowEpochMs, LapTrigger.MANUAL)
        return true
    }

    fun addMarker(text: String, nowEpochMs: Long): Boolean {
        if (state != WorkoutState.RECORDING && state != WorkoutState.PAUSED) return false
        markers += WorkoutMarker(nowEpochMs, text)
        return true
    }

    fun currentLapNumber(): Int = laps.size + 1

    fun currentLapDistanceM(): Double = (distanceM - lapStartDistance).coerceAtLeast(0.0)

    private fun closeLap(now: Long, trigger: LapTrigger) {
        val timer = timerMs(now)
        laps += WorkoutLap(
            trigger = trigger,
            startEpochMs = lapStartMs,
            endEpochMs = now,
            timerMs = timer - lapStartTimerMs,
            distanceM = distanceM - lapStartDistance,
            caloriesKcal = caloriesKcal - lapStartEnergy,
            totalAscentM = totalAscentM - lapStartAscent,
            totalDescentM = totalDescentM - lapStartDescent,
            firstSampleIndex = lapStartSample,
            sampleCount = samples.size - lapStartSample,
        )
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
        val hasTrailingProgress = timerMs(nowEpochMs) > lapStartTimerMs || distanceM > lapStartDistance
        if (laps.isEmpty() || hasTrailingProgress) {
            closeLap(nowEpochMs, LapTrigger.SESSION_END)
        }
        completedTimerMs = timerMs(nowEpochMs)
        state = WorkoutState.FINISHED
        events += TimerEvent(nowEpochMs / 1000, TimerEventType.STOP_ALL, samples.size)
        return WorkoutResult(
            startEpochMs = startMs,
            endEpochMs = nowEpochMs,
            timerMs = completedTimerMs,
            distanceM = distanceM,
            caloriesKcal = caloriesKcal,
            totalAscentM = totalAscentM,
            totalDescentM = totalDescentM,
            samples = samples.toList(),
            laps = laps.toList(),
            timerEvents = events.toList(),
            markers = markers.toList(),
        )
    }
}
