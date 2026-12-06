package org.opentreadecg.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opentreadecg.app.AppContainer
import org.opentreadecg.app.R
import org.opentreadecg.app.data.SafLookupResult
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.core.export.ExportStatus
import org.opentreadecg.core.export.ExportTargetType

fun AppSettings.folderUri(type: ExportTargetType): String? = when (type) {
    ExportTargetType.ECG_CSV -> ecgSafTreeUri
    ExportTargetType.WORKOUT_FIT -> fitSafTreeUri
}

private fun AppSettings.withFolder(type: ExportTargetType, uri: String?, label: String?): AppSettings = when (type) {
    ExportTargetType.ECG_CSV -> copy(ecgSafTreeUri = uri, ecgSafFolderLabel = label)
    ExportTargetType.WORKOUT_FIT -> copy(fitSafTreeUri = uri, fitSafFolderLabel = label)
}

/** Device storage ids look like `primary:Documents/ECG`, whose path says more than the bare folder name. */
internal fun folderLabel(documentId: String, displayName: String?): String {
    val path = documentId.substringAfter(':', "").trim('/')
    return path.ifEmpty { null } ?: displayName?.ifBlank { null } ?: documentId
}

fun Context.toast(@StringRes message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

/** Returns a function that asks for a folder, saves it, then calls [onSaved]. */
@Composable
fun rememberFolderPicker(container: AppContainer, onSaved: (ExportTargetType) -> Unit = {}): (ExportTargetType) -> Unit {
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<ExportTargetType?>(null) }
    val launcher = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        val type = pending
        pending = null
        if (uri != null && type != null) {
            container.applicationScope.launch {
                try {
                    container.safGateway.persistTreePermission(uri)
                } catch (_: SecurityException) {
                    withContext(Dispatchers.Main) { context.toast(R.string.sync_folder_denied) }
                    return@launch
                }
                val label = withContext(Dispatchers.IO) { container.readFolderLabel(uri) }
                context.applicationContext.replaceFolder(container, type, uri.toString(), label)
                onSaved(type)
            }
        }
    }
    return { type ->
        pending = type
        try {
            launcher.launch(null)
        } catch (_: ActivityNotFoundException) {
            context.toast(R.string.sync_no_picker)
        }
    }
}

private fun AppContainer.readFolderLabel(tree: Uri): String {
    val documentId = DocumentsContract.getTreeDocumentId(tree)
    val document = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
    val found = safGateway.lookupDocument(document.toString()) as? SafLookupResult.Found
    val isDeviceStorage = tree.authority == "com.android.externalstorage.documents"
    return if (isDeviceStorage) folderLabel(documentId, found?.displayName) else found?.displayName ?: documentId
}

/** Stores a new folder, or clears it when [uri] is null, and gives back access that is no longer used. */
suspend fun Context.replaceFolder(container: AppContainer, type: ExportTargetType, uri: String?, label: String?) {
    val previous = container.settingsStore.settings.first().folderUri(type)
    container.settingsStore.update { it.withFolder(type, uri, label) }
    val settings = container.settingsStore.settings.first()
    if (previous == null || ExportTargetType.entries.any { settings.folderUri(it) == previous }) return
    try {
        contentResolver.releasePersistableUriPermission(
            Uri.parse(previous),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    } catch (_: SecurityException) {
        // The grant was already revoked.
    }
}

/** Copies one file, even if it was exported before. Outlives the screen that asked for it. */
fun AppContainer.exportFile(sessionId: String, fileName: String) {
    applicationScope.launch {
        val record = sessionRepository.session(sessionId)?.artifacts?.find { it.fileName == fileName }?.export
        val folder = record?.let { settingsStore.settings.first().folderUri(it.targetType) } ?: return@launch
        safExporter.exportArtifact(sessionId, fileName, folder, forceReexport = record.status == ExportStatus.EXPORTED)
    }
}

/** Copies every file of one type that is not in its current folder yet. */
fun AppContainer.exportPending(sessionId: String, type: ExportTargetType) {
    applicationScope.launch {
        val folder = settingsStore.settings.first().folderUri(type) ?: return@launch
        sessionRepository.session(sessionId)?.artifacts.orEmpty()
            .filter { it.export.targetType == type }
            .forEach { safExporter.exportArtifact(sessionId, it.fileName, folder) }
    }
}

fun Context.shareFiles(container: AppContainer, sessionId: String, fileName: String? = null) {
    val intent = container.shareIntents.shareSession(sessionId, fileName)
    if (intent == null) toast(R.string.share_unavailable) else startActivity(intent)
}
