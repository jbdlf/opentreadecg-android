package org.opentreadecg.app.model

import org.opentreadecg.core.workout.HrZone
import org.opentreadecg.core.workout.WorkoutState

/** Stable keys the UI maps to localized strings. */
object RecordingWarnings {
    const val STORAGE_ERROR = "storage_error"
    const val ECG_STORAGE_ERROR = "ecg_storage_error"
    const val ECG_LIMIT_REACHED = "ecg_limit_reached"
    const val FINALIZE_FAILED = "finalize_failed"
    const val DEVICE_NOT_CONFIGURED = "device_not_configured"
    const val SERVICE_START_FAILED = "service_start_failed"
}

/**
 * Immutable UI state. While a finished session is being written to disk, [workoutState] is already
 * `FINISHED` and [activeSessionId] is still set; afterwards [lastFinishedSession] is populated.
 */
data class LiveRecordingSnapshot(
    val mode: RecordingMode? = null,
    val workoutState: WorkoutState = WorkoutState.IDLE,
    val timerMs: Long = 0L,
    val elapsedMs: Long = 0L,
    val speedKmh: Double? = null,
    val paceSecPerKm: Double? = null,
    val distanceM: Double = 0.0,
    val inclinePct: Double? = null,
    val totalAscentM: Double = 0.0,
    val totalDescentM: Double = 0.0,
    val caloriesKcal: Double = 0.0,
    val currentLapNumber: Int = 1,
    val currentLapDistanceM: Double = 0.0,
    /** Polar H10 heart rate only. */
    val heartRateBpm: Int? = null,
    val hrZone: HrZone? = null,
    val latestRrMs: Double? = null,
    val rrCount: Int = 0,
    val h10State: BleConnectionState = BleConnectionState.DISCONNECTED,
    val h10BatteryPct: Int? = null,
    val h10ContactStatus: Boolean? = null,
    val h10ContactSupported: Boolean = false,
    val h10SignalFresh: Boolean = false,
    val ftmsState: BleConnectionState = BleConnectionState.DISCONNECTED,
    /** Diagnostic display only; never stored as workout heart rate. */
    val treadmillGripHrBpm: Int? = null,
    val ecgSampleCount: Long = 0L,
    val recentMarkers: List<SessionMarker> = emptyList(),
    val activeSessionId: String? = null,
    val lastFinishedSession: SessionMetadata? = null,
    val warningKey: String? = null,
)
