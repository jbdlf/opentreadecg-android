package org.opentreadecg.app.model

import kotlinx.serialization.Serializable
import org.opentreadecg.core.export.ArtifactExportRecord

@Serializable
data class SessionMarker(val epochMs: Long, val text: String)

/** A finalized shareable file. [relativePath] is relative to `filesDir`, under `artifacts/<sessionId>/`. */
@Serializable
data class SessionArtifact(
    val export: ArtifactExportRecord,
    val byteSize: Long,
    val relativePath: String,
) {
    val fileName: String get() = export.expectedFileName
}

@Serializable
data class SessionMetadata(
    val sessionId: String,
    val mode: RecordingMode,
    val startEpochMs: Long,
    val endEpochMs: Long? = null,
    val timerMs: Long = 0L,
    val distanceM: Double = 0.0,
    val caloriesKcal: Double = 0.0,
    val totalAscentM: Double = 0.0,
    val totalDescentM: Double = 0.0,
    val avgHrBpm: Int? = null,
    val maxHrBpm: Int? = null,
    val lapCount: Int = 0,
    /** ECG samples written to CSV. */
    val sampleCount: Long = 0L,
    val markers: List<SessionMarker> = emptyList(),
    /** RR intervals that arrived but had no ECG row to be placed on. */
    val trailingRrCount: Int = 0,
    val trailingRrMs: List<Double> = emptyList(),
    val artifacts: List<SessionArtifact> = emptyList(),
    val inProgress: Boolean = true,
    val lastSyncedCsvFile: String? = null,
    val lastSyncedCsvOffset: Long = 0L,
)
