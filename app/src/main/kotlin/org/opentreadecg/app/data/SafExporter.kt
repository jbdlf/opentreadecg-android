package org.opentreadecg.app.data

import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.core.export.ArtifactExportRecord
import org.opentreadecg.core.export.ExportStateMachine
import org.opentreadecg.core.export.ExportStatus
import org.opentreadecg.core.export.ExportTargetType
import org.opentreadecg.core.export.sha256Hex

/** Blocking document operations, kept behind an interface so export logic runs in JVM tests. */
interface SafDocumentGateway {
    /** Null when the document is gone or unreadable. */
    fun displayName(documentUri: String): String?

    /** Must throw, rather than return null, when the folder cannot be listed. */
    fun findByName(treeUri: String, fileName: String): String?
    fun create(treeUri: String, mimeType: String, fileName: String): String
    fun openForOverwrite(documentUri: String): OutputStream
    fun openForRead(documentUri: String): InputStream
    fun delete(documentUri: String)
}

fun ExportTargetType.mimeType(): String = when (this) {
    ExportTargetType.ECG_CSV -> "text/csv"
    ExportTargetType.WORKOUT_FIT -> "application/octet-stream"
}

/** Copies artifacts into the user's folders. Private local files are only ever read. */
class SafExporter(
    private val repository: SessionRepository,
    private val gateway: SafDocumentGateway,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val diagnostics: DiagnosticSink = DiagnosticSink.None,
) {
    // Keyed by artifact rather than artifact + folder: one record tracks the export, so two folders
    // must not update it at once either.
    private val locks = ConcurrentHashMap<Pair<String, String>, Mutex>()

    /** Exports each artifact to the folder configured for its type; types without a folder are skipped. */
    suspend fun exportSession(
        sessionId: String,
        settings: AppSettings,
        forceReexport: Boolean = false,
    ): List<ArtifactExportRecord> = repository.session(sessionId)?.artifacts.orEmpty().mapNotNull { artifact ->
        val treeUri = when (artifact.export.targetType) {
            ExportTargetType.ECG_CSV -> settings.ecgSafTreeUri
            ExportTargetType.WORKOUT_FIT -> settings.fitSafTreeUri
        }
        treeUri?.let { exportArtifact(sessionId, artifact.fileName, it, forceReexport) }
    }

    /** Returns the resulting record, or null if the artifact no longer exists. */
    suspend fun exportArtifact(
        sessionId: String,
        fileName: String,
        treeUri: String,
        forceReexport: Boolean = false,
    ): ArtifactExportRecord? = locks.getOrPut(sessionId to fileName) { Mutex() }.withLock {
        withContext(io) {
            val started = repository.updateExport(sessionId, fileName) {
                // Holding the lock, a leftover EXPORTING state can only come from an aborted attempt.
                ExportStateMachine.begin(ExportStateMachine.recover(it), treeUri, forceReexport)
            }
            if (started?.status != ExportStatus.EXPORTING) return@withContext started
            try {
                copyAndVerify(sessionId, started, treeUri)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { fail(sessionId, fileName, "interrupted") }
                throw e
            } catch (e: Exception) {
                diagnostics.logError("export_failed", e)
                fail(sessionId, fileName, errorCode(e))
            }
        }
    }

    private suspend fun copyAndVerify(
        sessionId: String,
        started: ArtifactExportRecord,
        treeUri: String,
    ): ArtifactExportRecord? {
        val fileName = started.expectedFileName
        val local = repository.resolveShareableArtifact(sessionId, fileName) ?: throw LocalArtifactMissing()
        var created = false
        val documentUri = started.exportedDocumentUri?.takeIf { gateway.displayName(it) == fileName }
            ?: gateway.findByName(treeUri, fileName)
            ?: gateway.create(treeUri, started.targetType.mimeType(), fileName).also { created = true }
        repository.updateExport(sessionId, fileName) { ExportStateMachine.documentCreated(it, documentUri) }
            ?: return null

        val actualName = gateway.displayName(documentUri).orEmpty()
        if (actualName == fileName) {
            gateway.openForOverwrite(documentUri).use { output ->
                local.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
        // Verified through a fresh stream: the provider's stored bytes and name are what count.
        val finalName = gateway.displayName(documentUri).orEmpty()
        val actualSha = gateway.openForRead(documentUri).use(::sha256Hex)
        val result = repository.updateExport(sessionId, fileName) {
            ExportStateMachine.verify(it, finalName, actualSha)
        }
        if (created && finalName.isNotEmpty() && finalName != fileName) {
            // Remove our own misnamed document so retries do not pile up copies.
            runCatching { gateway.delete(documentUri) }
        }
        return result
    }

    private suspend fun fail(sessionId: String, fileName: String, error: String): ArtifactExportRecord? =
        repository.updateExport(sessionId, fileName) {
            if (it.status == ExportStatus.EXPORTING) ExportStateMachine.fail(it, error) else it
        }

    private fun errorCode(error: Exception): String = when (error) {
        is LocalArtifactMissing -> "local_file_missing"
        is SecurityException -> "permission_revoked"
        is FileNotFoundException, is IllegalArgumentException -> "destination_missing"
        is IOException -> "io_error"
        else -> "provider_error"
    }

    private class LocalArtifactMissing : IOException()
}
