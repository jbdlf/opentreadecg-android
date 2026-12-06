package org.opentreadecg.core.workout

import kotlinx.serialization.Serializable

enum class HrZone { Z1, Z2, Z3 }

@Serializable
data class HrZoneConfig(val lt1Bpm: Int = 140, val lt2Bpm: Int = 165) {
    init { require(lt1Bpm >= 30 && lt1Bpm < lt2Bpm && lt2Bpm <= 230) }
    fun zone(bpm: Int): HrZone = when {
        bpm < lt1Bpm -> HrZone.Z1
        bpm < lt2Bpm -> HrZone.Z2
        else -> HrZone.Z3
    }
}

enum class WorkoutState { IDLE, RECORDING, PAUSED, FINISHED }
enum class TimerEventType { START, STOP, STOP_ALL }
enum class LapTrigger { MANUAL, DISTANCE, SESSION_END }

// Position among records disambiguates transitions that quantize to the same FIT second.
data class TimerEvent(val timestampEpochSec: Long, val type: TimerEventType, val recordsBefore: Int)
data class WorkoutSample(
    val timestampEpochSec: Long,
    val distanceM: Double,
    val speedMs: Double?,
    val altitudeM: Double,
    val inclinePct: Double?,
    val heartRateBpm: Int?,
    val hrZone: HrZone?,
    val cadenceSpm: Double? = null,
)
data class WorkoutMarker(val timestampEpochMs: Long, val text: String)
data class WorkoutLap(
    val trigger: LapTrigger,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val timerMs: Long,
    val distanceM: Double,
    val caloriesKcal: Double,
    val totalAscentM: Double,
    val totalDescentM: Double,
    val firstSampleIndex: Int,
    val sampleCount: Int,
)
data class WorkoutResult(
    val startEpochMs: Long,
    val endEpochMs: Long,
    val timerMs: Long,
    val distanceM: Double,
    val caloriesKcal: Double,
    val totalAscentM: Double,
    val totalDescentM: Double,
    val samples: List<WorkoutSample>,
    val laps: List<WorkoutLap>,
    val timerEvents: List<TimerEvent>,
    val markers: List<WorkoutMarker>,
)
