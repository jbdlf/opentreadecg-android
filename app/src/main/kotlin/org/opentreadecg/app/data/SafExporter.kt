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

sealed interface SafLookupResult {
    data class Found(val displayName: String) : SafLookupResult
    data object NotFound : SafLookupResult
    data class Inconclusive(val reason: String) : SafLookupResult
}

sealed interface SafFindResult {
    data class Found(val documentUri: String) : SafFindResult
    data object NotFoundComplete : SafFindResult
    data class Inconclusive(val reason: String) : SafFindResult
}

/** Blocking document operations, kept behind an interface so export logic runs in JVM tests. */
interface SafDocumentGateway {
    fun lookupDocument(documentUri: String): SafLookupResult
    fun findByName(treeUri: String, fileName: String): SafFindResult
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
        val documentUri = resolveOrCreateDestination(started, treeUri, fileName) { created = true }

        repository.updateExport(sessionId, fileName) { ExportStateMachine.documentCreated(it, documentUri) }
            ?: return null

        val preWriteName = when (val lookup = gateway.lookupDocument(documentUri)) {
            is SafLookupResult.Found -> lookup.displayName
            SafLookupResult.NotFound -> ""
            is SafLookupResult.Inconclusive -> throw InconclusiveProviderError(lookup.reason)
        }
        if (preWriteName == fileName) {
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

        val finalName = when (val lookup = gateway.lookupDocument(documentUri)) {
            is SafLookupResult.Found -> lookup.displayName
            SafLookupResult.NotFound -> ""
            is SafLookupResult.Inconclusive -> throw InconclusiveProviderError(lookup.reason)
        }
        val actualSha = gateway.openForRead(documentUri).use(::sha256Hex)
        val result = repository.updateExport(sessionId, fileName) {
            ExportStateMachine.verify(it, finalName, actualSha)
        }
        if (created && finalName.isNotEmpty() && finalName != fileName) {
            runCatching { gateway.delete(documentUri) }
        }
        return result
    }

    private fun resolveOrCreateDestination(
        started: ArtifactExportRecord,
        treeUri: String,
        fileName: String,
        onCreated: () -> Unit,
    ): String {
        val existingUri = started.exportedDocumentUri
        if (existingUri != null) {
            when (val lookup = gateway.lookupDocument(existingUri)) {
                is SafLookupResult.Found -> if (lookup.displayName == fileName) return existingUri
                is SafLookupResult.Inconclusive -> throw InconclusiveProviderError(lookup.reason)
                SafLookupResult.NotFound -> Unit
            }
        }
        return when (val found = gateway.findByName(treeUri, fileName)) {
            is SafFindResult.Found -> found.documentUri
            SafFindResult.NotFoundComplete -> gateway.create(treeUri, started.targetType.mimeType(), fileName)
                .also { onCreated() }
            is SafFindResult.Inconclusive -> throw InconclusiveProviderError(found.reason)
        }
    }

    private suspend fun fail(sessionId: String, fileName: String, error: String): ArtifactExportRecord? =
        repository.updateExport(sessionId, fileName) {
            if (it.status == ExportStatus.EXPORTING) ExportStateMachine.fail(it, error) else it
        }

    private fun errorCode(error: Exception): String = when (error) {
        is LocalArtifactMissing -> "local_file_missing"
        is InconclusiveProviderError -> if (error.reason.startsWith("permission_revoked")) {
            "permission_revoked"
        } else {
            "provider_inconclusive"
        }
        is SecurityException -> "permission_revoked"
        is FileNotFoundException, is IllegalArgumentException -> "destination_missing"
        is IOException -> "io_error"
        else -> "provider_error"
    }

    private class LocalArtifactMissing : IOException()
    private class InconclusiveProviderError(val reason: String) : IOException(reason)
}
