package org.opentreadecg.app.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import org.opentreadecg.core.export.ExportTargetType

/** Builds system share-sheet intents that grant read access to individual files only. */
class ShareIntentFactory(
    private val context: Context,
    private val repository: SessionRepository,
    private val diagnosticLogger: DiagnosticLogger,
) {
    /** Shares one artifact, or all artifacts of the session when [fileName] is null. */
    fun shareSession(sessionId: String, fileName: String? = null): Intent? {
        val artifacts = repository.history.value.find { it.sessionId == sessionId }?.artifacts.orEmpty()
            .filter { fileName == null || it.fileName == fileName }
        val files = artifacts.mapNotNull { repository.resolveShareableArtifact(sessionId, it.fileName) }
        val mimeTypes = artifacts.map { it.export.targetType }.distinct().map(ExportTargetType::mimeType)
        return share(files, mimeTypes.singleOrNull() ?: "*/*")
    }

    suspend fun shareDiagnostics(): Intent? = share(diagnosticLogger.files(), "application/octet-stream")

    private fun share(files: List<File>, mimeType: String): Intent? {
        if (files.isEmpty()) return null
        val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
        }
        intent.type = mimeType
        // The chooser only forwards grants for URIs that are also in the clip data.
        intent.clipData = ClipData.newRawUri(null, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(intent, null)
    }
}
