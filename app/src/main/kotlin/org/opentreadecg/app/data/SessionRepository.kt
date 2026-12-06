package org.opentreadecg.app.data

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.model.SessionArtifact
import org.opentreadecg.app.model.SessionMarker
import org.opentreadecg.app.model.SessionMetadata
import org.opentreadecg.core.ecg.EcgRecordingResult
import org.opentreadecg.core.export.ArtifactExportRecord
import org.opentreadecg.core.export.ExportStateMachine
import org.opentreadecg.core.export.ExportTargetType
import org.opentreadecg.core.export.sha256Hex
import org.opentreadecg.core.fit.FitActivityWriter
import org.opentreadecg.core.workout.LapTrigger
import org.opentreadecg.core.workout.WorkoutResult

/** Private files of a session being recorded. */
class SessionWorkspace(val metadata: SessionMetadata, val directory: File, val journalFile: File) {
    val filePrefix: String get() = artifactPrefix(metadata.sessionId)
}

// The session id carries a random suffix, so an exported name never matches another session's file.
private fun artifactPrefix(sessionId: String) = "OpenTreadECG_$sessionId"

/**
 * Owns all session files.
 *
 * - `sessions/<id>/`: `session.json`, the journal and in-progress files. Never shared.
 * - `artifacts/<id>/`: finalized `.csv` and `.fit` files only.
 *
 * `session.json` keeps `inProgress = true` until every artifact is in place, so recovery can safely
 * redo a finalization that was interrupted at any point.
 */
class SessionRepository(
    private val filesDir: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val diagnostics: DiagnosticSink = DiagnosticSink.None,
) {
    private val sessionsRoot = File(filesDir, "sessions")
    private val artifactsRoot = File(filesDir, "artifacts")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Guards [loaded], [busy] and `session.json` writes. Long file work runs outside it. */
    private val mutex = Mutex()
    private val recoveryMutex = Mutex()
    private var loaded: MutableMap<String, SessionMetadata>? = null

    /** Sessions being recorded or finalized by this process; recovery must leave them alone. */
    private val busy = mutableSetOf<String>()

    private val mutableHistory = MutableStateFlow<List<SessionMetadata>>(emptyList())

    /** Finished sessions, newest first. */
    val history: StateFlow<List<SessionMetadata>> = mutableHistory.asStateFlow()

    suspend fun createSession(mode: RecordingMode, startEpochMs: Long): SessionWorkspace = locked { sessions ->
        var id: String
        do {
            id = ID_TIME.format(Instant.ofEpochMilli(startEpochMs)) +
                "_%06x".format(Locale.US, Random.nextInt(0x1000000))
        } while (id in sessions || sessionDir(id).exists())
        val metadata = SessionMetadata(sessionId = id, mode = mode, startEpochMs = startEpochMs)
        DurableFiles.createDirectory(sessionsRoot)
        DurableFiles.createDirectory(sessionDir(id))
        save(sessions, metadata)
        busy += id
        SessionWorkspace(metadata, sessionDir(id), journalFile(id))
    }

    /** Records how much of the active CSV part is known to be on disk. */
    suspend fun checkpointCsv(sessionId: String, fileName: String, syncedOffset: Long) {
        locked { sessions ->
            val current = sessions[sessionId] ?: return@locked
            save(sessions, current.copy(lastSyncedCsvFile = fileName, lastSyncedCsvOffset = syncedOffset))
        }
    }

    /** Removes a session whose startup failed before recording began. */
    suspend fun abortSession(sessionId: String) = withContext(io) {
        try {
            locked { sessions ->
                if (sessions[sessionId]?.inProgress == true) remove(sessions, sessionId)
            }
        } finally {
            release(sessionId)
        }
    }

    /**
     * Publishes a session's artifacts. Pass a null [ecg] when the CSV writer failed, so whatever it left
     * behind is salvaged. [trailingRrMs] is persisted before moving artifacts so interrupted finalization
     * never loses unmatched RR intervals.
     */
    suspend fun finalizeSession(
        sessionId: String,
        workout: WorkoutResult,
        ecg: EcgRecordingResult?,
        trailingRrMs: List<Double> = ecg?.trailingRrMs.orEmpty(),
    ): SessionMetadata = withContext(io) {
        try {
            val current = locked { sessions ->
                val stored = requireNotNull(sessions[sessionId])
                if (trailingRrMs.isNotEmpty() && stored.trailingRrMs != trailingRrMs) {
                    val withTrailing = stored.copy(
                        trailingRrCount = trailingRrMs.size,
                        trailingRrMs = trailingRrMs,
                    )
                    save(sessions, withTrailing)
                    withTrailing
                } else {
                    stored
                }
            }
            val finished = if (ecg == null) {
                publish(current, workout, salvageCsvParts(current))
            } else {
                val parts = ecg.parts.map { CsvPart(it.file, it.sha256Hex) }
                publish(current, workout, EcgData(parts, ecg.sampleCount))
            }
            locked { save(it, finished) }
            finished
        } finally {
            release(sessionId)
        }
    }

    /** Finalizes sessions left in progress by a crash. Safe to call at any time, including mid-recording. */
    suspend fun recoverInterruptedSessions(): List<SessionMetadata> = recoveryMutex.withLock {
        val interrupted = locked { sessions ->
            sessions.values.filter { it.inProgress && it.sessionId !in busy }.onEach { busy += it.sessionId }
        }
        withContext(io) {
            interrupted.mapNotNull { session ->
                try {
                    recover(session)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    diagnostics.logError("session_recovery_failed", e)
                    null
                } finally {
                    release(session.sessionId)
                }
            }
        }
    }

    private suspend fun recover(session: SessionMetadata): SessionMetadata? {
        val ecg = salvageCsvParts(session)
        val journal = journalFile(session.sessionId)
        val workout = replayJournal(journal)
        // An unreadable journal is kept for inspection; only a session with no durable progress is dropped.
        val recordedNothing = if (workout == null) {
            journal.length() == 0L
        } else {
            workout.samples.isEmpty() &&
                workout.markers.isEmpty() &&
                workout.distanceM <= 0.0 &&
                workout.caloriesKcal <= 0.0 &&
                workout.laps.none { it.trigger != LapTrigger.SESSION_END || it.distanceM > 0.0 || it.timerMs > 0L }
        }
        if (ecg.parts.isEmpty() && session.trailingRrMs.isEmpty() && recordedNothing) {
            locked { remove(it, session.sessionId) }
            return null
        }
        val finished = publish(session, workout, ecg)
        locked { save(it, finished) }
        diagnostics.log("session_recovered", mapOf("mode" to session.mode))
        return finished
    }

    private class CsvPart(val file: File, val sha256Hex: String)
    private class EcgData(val parts: List<CsvPart>, val sampleCount: Long, val endEpochMs: Long? = null)

    /** Parts may already be in `artifacts/` if a previous finalization was interrupted between moves. */
    private fun salvageCsvParts(session: SessionMetadata): EcgData {
        val published = csvFiles(artifactDir(session.sessionId))
        val unpublished = csvFiles(sessionDir(session.sessionId))
        // Every part except the last was synced and closed when the writer rotated.
        val last = unpublished.maxWithOrNull(EcgCsvSalvage.partOrder)
        val parts = mutableListOf<CsvPart>()
        var rows = 0L
        var endNs = 0L
        for (file in (published + unpublished).sortedWith(EcgCsvSalvage.partOrder)) {
            val trusted = when {
                file != last -> Long.MAX_VALUE
                file.name == session.lastSyncedCsvFile -> session.lastSyncedCsvOffset
                else -> 0L
            }
            val result = EcgCsvSalvage.repair(file, trusted) ?: continue
            parts += CsvPart(file, sha256Hex(file))
            rows += result.rows
            endNs = result.lastNs
        }
        return EcgData(parts, rows, (endNs / 1_000_000L).takeIf { rows > 0 })
    }

    private fun csvFiles(directory: File): List<File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".csv") }.orEmpty().toList()

    private fun publish(session: SessionMetadata, workout: WorkoutResult?, ecg: EcgData): SessionMetadata {
        val id = session.sessionId
        val artifacts = mutableListOf<SessionArtifact>()
        val writesFit = session.mode.usesTreadmill && workout != null
        if (ecg.parts.isNotEmpty() || writesFit) {
            DurableFiles.createDirectory(artifactsRoot)
            DurableFiles.createDirectory(artifactDir(id))
        }
        for (part in ecg.parts) {
            val target = File(artifactDir(id), part.file.name)
            if (part.file != target) DurableFiles.moveAtomically(part.file, target)
            artifacts += artifact(id, ExportTargetType.ECG_CSV, target, part.sha256Hex)
        }
        if (writesFit) {
            val target = File(artifactDir(id), "${artifactPrefix(id)}.fit")
            val temporary = File(sessionDir(id), "${target.name}.tmp")
            FitActivityWriter.write(temporary, workout)
            DurableFiles.moveAtomically(temporary, target)
            artifacts += artifact(id, ExportTargetType.WORKOUT_FIT, target, sha256Hex(target))
        }
        val heartRates = workout?.samples.orEmpty().mapNotNull { it.heartRateBpm }
        val endEpochMs = workout?.endEpochMs ?: ecg.endEpochMs ?: session.startEpochMs
        return session.copy(
            endEpochMs = endEpochMs,
            timerMs = workout?.timerMs ?: (endEpochMs - session.startEpochMs).coerceAtLeast(0L),
            distanceM = workout?.distanceM ?: 0.0,
            caloriesKcal = workout?.caloriesKcal ?: 0.0,
            totalAscentM = workout?.totalAscentM ?: 0.0,
            totalDescentM = workout?.totalDescentM ?: 0.0,
            avgHrBpm = heartRates.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
            maxHrBpm = heartRates.maxOrNull(),
            lapCount = workout?.laps?.size ?: 0,
            sampleCount = ecg.sampleCount,
            markers = workout?.markers.orEmpty().map { SessionMarker(it.timestampEpochMs, it.text) },
            artifacts = artifacts,
            inProgress = false,
        )
    }

    private fun artifact(id: String, type: ExportTargetType, file: File, sha256Hex: String) = SessionArtifact(
        export = ArtifactExportRecord(type, file.name, sha256Hex),
        byteSize = file.length(),
        relativePath = "artifacts/$id/${file.name}",
    )

    suspend fun session(sessionId: String): SessionMetadata? = locked { it[sessionId] }

    /** Persists a new export state. Returns null if the session or artifact no longer exists. */
    suspend fun updateExport(
        sessionId: String,
        fileName: String,
        transform: (ArtifactExportRecord) -> ArtifactExportRecord,
    ): ArtifactExportRecord? = locked { sessions ->
        val session = sessions[sessionId]?.takeUnless { it.inProgress } ?: return@locked null
        val current = session.artifacts.find { it.fileName == fileName } ?: return@locked null
        val updated = transform(current.export)
        if (updated != current.export) {
            val artifacts = session.artifacts.map { if (it === current) it.copy(export = updated) else it }
            save(sessions, session.copy(artifacts = artifacts))
        }
        updated
    }

    /** Deletes a finished session's private files. Copies exported to user folders are not touched. */
    suspend fun deleteSession(sessionId: String): Boolean = locked { sessions ->
        if (sessions[sessionId]?.inProgress != false) return@locked false
        remove(sessions, sessionId)
        true
    }

    /** The only way to obtain a file for sharing: it must be a listed artifact of a finished session. */
    fun resolveShareableArtifact(sessionId: String, fileName: String): File? {
        val artifact = history.value.find { it.sessionId == sessionId }
            ?.artifacts?.find { it.fileName == fileName } ?: return null
        val directory = artifactDir(sessionId).canonicalFile
        val file = File(filesDir, artifact.relativePath).canonicalFile
        return file.takeIf {
            it.parentFile == directory && it.name == fileName && it.extension in SHAREABLE_EXTENSIONS && it.isFile
        }
    }

    private suspend fun release(sessionId: String) =
        withContext(NonCancellable) { mutex.withLock { busy -= sessionId } }

    private suspend fun <T> locked(block: suspend (MutableMap<String, SessionMetadata>) -> T): T =
        withContext(io) { mutex.withLock { block(loaded ?: load().also { loaded = it }) } }

    /** Runs once per process, before any export can start, so `EXPORTING` always means interrupted. */
    private fun load(): MutableMap<String, SessionMetadata> {
        val sessions = mutableMapOf<String, SessionMetadata>()
        for (directory in sessionsRoot.listFiles().orEmpty()) {
            val file = File(directory, METADATA_FILE)
            if (!file.isFile) continue
            val stored = try {
                json.decodeFromString(SessionMetadata.serializer(), file.readText())
            } catch (e: Exception) {
                diagnostics.logError("session_metadata_unreadable", e)
                continue
            }
            if (stored.sessionId != directory.name) continue
            sessions[stored.sessionId] = stored.copy(
                artifacts = stored.artifacts.map { it.copy(export = ExportStateMachine.recover(it.export)) },
            )
        }
        publishHistory(sessions)
        return sessions
    }

    private fun save(sessions: MutableMap<String, SessionMetadata>, metadata: SessionMetadata) {
        val bytes = json.encodeToString(SessionMetadata.serializer(), metadata).toByteArray()
        DurableFiles.writeAtomically(File(sessionDir(metadata.sessionId), METADATA_FILE), bytes)
        val previous = sessions.put(metadata.sessionId, metadata)
        if (!metadata.inProgress || previous?.inProgress == false) publishHistory(sessions)
    }

    private fun remove(sessions: MutableMap<String, SessionMetadata>, sessionId: String) {
        // Metadata goes last, so an interrupted deletion can be repeated.
        if (!artifactDir(sessionId).deleteRecursively()) throw IOException("Could not delete artifacts")
        sessionDir(sessionId).listFiles().orEmpty().filter { it.name != METADATA_FILE }.forEach { it.delete() }
        if (!sessionDir(sessionId).deleteRecursively()) throw IOException("Could not delete session")
        sessions -= sessionId
        publishHistory(sessions)
    }

    private fun publishHistory(sessions: Map<String, SessionMetadata>) {
        mutableHistory.value = sessions.values.filter { !it.inProgress }.sortedByDescending { it.startEpochMs }
    }

    private fun sessionDir(id: String) = File(sessionsRoot, id)
    private fun artifactDir(id: String) = File(artifactsRoot, id)
    private fun journalFile(id: String) = File(sessionDir(id), "workout_journal.jsonl")

    private companion object {
        const val METADATA_FILE = "session.json"
        val SHAREABLE_EXTENSIONS = setOf("csv", "fit")
        val ID_TIME: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)
    }
}
