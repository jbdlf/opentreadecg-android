package org.opentreadecg.app.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opentreadecg.app.R

enum class LicenseDocument(val asset: String, @param:StringRes val title: Int, @param:StringRes val hint: Int) {
    APP("licenses/LICENSE", R.string.license_app, R.string.license_app_hint),
    NOTICE("licenses/NOTICE", R.string.license_notice, R.string.license_notice_hint),
    POLAR_SDK("licenses/Polar_SDK_License.txt", R.string.license_polar, R.string.license_polar_hint),
}

@Composable
fun DisclaimerDialog(confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.HealthAndSafety, contentDescription = null) },
        title = { Text(stringResource(R.string.disclaimer_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.disclaimer_purpose))
                Text(stringResource(R.string.disclaimer_not_medical))
                Text(stringResource(R.string.disclaimer_safety))
            }
        },
        confirmButton = { TextButton(onConfirm) { Text(confirm) } },
    )
}

private const val WRAPPED_LINE_MIN = 50
private const val WRAPPED_LINE_MAX = 80

/**
 * Splits a license into paragraphs. Text files wrapped at 80 columns would break badly on a phone, so a
 * line that looks wrapped is joined with the next one. No words are added or removed.
 */
internal fun licenseParagraphs(text: String): List<String> {
    val paragraphs = mutableListOf<String>()
    var previousLength = 0
    for (line in text.lines()) {
        val content = line.trim()
        if (content.isNotEmpty() && content.all { it == '=' }) {
            previousLength = 0
            continue
        }
        if (content.isNotEmpty()) {
            if (previousLength in WRAPPED_LINE_MIN..WRAPPED_LINE_MAX) {
                paragraphs[paragraphs.lastIndex] += " $content"
            } else {
                paragraphs += content
            }
        }
        previousLength = if (content.isEmpty()) 0 else line.trimEnd().length
    }
    return paragraphs
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicenseViewer(document: LicenseDocument, onClose: () -> Unit) {
    val assets = LocalContext.current.assets
    var paragraphs by remember { mutableStateOf(emptyList<String>()) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(document) {
        loadFailed = false
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                licenseParagraphs(assets.open(document.asset).bufferedReader().use { it.readText() })
            }.getOrNull()
        }
        if (loaded == null) {
            loadFailed = true
            paragraphs = emptyList()
        } else {
            paragraphs = loaded
        }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(document.title)) },
                    navigationIcon = {
                        IconButton(onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.action_close)) }
                    },
                )
            },
        ) { padding ->
            SelectionContainer {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = padding.calculateTopPadding(),
                        bottom = padding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (loadFailed) {
                        item { Text(stringResource(R.string.license_load_error), style = MaterialTheme.typography.bodyMedium) }
                    } else {
                        items(paragraphs) { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        }
    }
}
