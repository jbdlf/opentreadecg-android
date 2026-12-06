package org.opentreadecg.app.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.opentreadecg.app.BuildConfig
import org.opentreadecg.app.R
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.ui.components.ContentCard
import org.opentreadecg.app.ui.components.IconDisc
import org.opentreadecg.app.ui.components.InclineProfileDialog
import org.opentreadecg.app.ui.components.RadioRow
import org.opentreadecg.app.ui.components.SectionTitle
import org.opentreadecg.app.ui.inclineProfileLabel
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.core.export.ExportTargetType
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.HrZoneConfig

/** [tag] is null for the system default. */
enum class AppLanguage(val tag: String?, @param:StringRes val label: Int) {
    SYSTEM(null, R.string.language_system),
    ENGLISH("en", R.string.language_english),
    PORTUGUESE("pt-BR", R.string.language_portuguese),
}

class SettingsActions(
    val pickFolder: (ExportTargetType) -> Unit,
    val clearFolder: (ExportTargetType) -> Unit,
    val setAutoExport: (Boolean) -> Unit,
    val setZones: (HrZoneConfig) -> Unit,
    val setAutoLap: (Boolean) -> Unit,
    val setIncline: (InclineScaleProfile) -> Unit,
    val setLanguage: (AppLanguage) -> Unit,
    val setDiagnostics: (Boolean) -> Unit,
    val shareDiagnostics: () -> Unit,
    val clearDiagnostics: () -> Unit,
)

private enum class SettingsDialog { ZONES, INCLINE, LANGUAGE, NOTICE }

@Composable
fun SettingsScreen(
    settings: AppSettings,
    language: AppLanguage,
    actions: SettingsActions,
    contentPadding: PaddingValues,
) {
    var dialog by rememberSaveable { mutableStateOf<SettingsDialog?>(null) }
    var license by rememberSaveable { mutableStateOf<LicenseDocument?>(null) }
    Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .widthIn(max = MaxContentWidth)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
            )
            SyncSection(settings, actions)
            TrainingSection(settings, actions) { dialog = it }

            SectionTitle(stringResource(R.string.settings_language), Modifier.padding(top = 14.dp))
            ContentCard {
                LinkRow(stringResource(R.string.settings_app_language), stringResource(language.label)) {
                    dialog = SettingsDialog.LANGUAGE
                }
            }

            DiagnosticsSection(settings, actions)

            SectionTitle(stringResource(R.string.settings_about), Modifier.padding(top = 14.dp))
            ContentCard {
                SettingsRow(
                    stringResource(R.string.app_name),
                    stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                )
                RowDivider()
                LinkRow(stringResource(R.string.disclaimer_title), stringResource(R.string.about_notice_hint)) {
                    dialog = SettingsDialog.NOTICE
                }
                LicenseDocument.entries.forEach { document ->
                    RowDivider()
                    LinkRow(stringResource(document.title), stringResource(document.hint)) { license = document }
                }
            }
        }
    }
    when (dialog) {
        null -> Unit
        SettingsDialog.ZONES -> ZonesDialog(
            settings.hrZones,
            onSave = {
                actions.setZones(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        SettingsDialog.INCLINE -> InclineProfileDialog(
            settings.inclineProfileFor(settings.ftmsAddress),
            onSave = {
                actions.setIncline(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        SettingsDialog.LANGUAGE -> LanguageDialog(
            language,
            onSelect = {
                dialog = null
                actions.setLanguage(it)
            },
            onDismiss = { dialog = null },
        )
        SettingsDialog.NOTICE -> DisclaimerDialog(
            confirm = stringResource(R.string.action_close),
            onConfirm = { dialog = null },
            onDismiss = { dialog = null },
        )
    }
    license?.let { LicenseViewer(it) { license = null } }
}

@Composable
private fun SyncSection(settings: AppSettings, actions: SettingsActions) {
    val signal = LocalSignalColors.current
    SectionTitle(stringResource(R.string.settings_sync), Modifier.padding(top = 10.dp))
    ContentCard {
        FolderRow(
            Icons.Rounded.MonitorHeart,
            signal.ecg,
            stringResource(R.string.sync_ecg_folder),
            isSet = settings.ecgSafTreeUri != null,
            label = settings.ecgSafFolderLabel,
            onPick = { actions.pickFolder(ExportTargetType.ECG_CSV) },
            onClear = { actions.clearFolder(ExportTargetType.ECG_CSV) },
        )
        RowDivider()
        FolderRow(
            Icons.AutoMirrored.Rounded.DirectionsRun,
            signal.treadmill,
            stringResource(R.string.sync_fit_folder),
            isSet = settings.fitSafTreeUri != null,
            label = settings.fitSafFolderLabel,
            onPick = { actions.pickFolder(ExportTargetType.WORKOUT_FIT) },
            onClear = { actions.clearFolder(ExportTargetType.WORKOUT_FIT) },
        )
        RowDivider()
        SwitchRow(
            stringResource(R.string.sync_auto_export),
            stringResource(R.string.sync_auto_export_hint),
            settings.autoExportOnFinish,
            actions.setAutoExport,
        )
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Icon(Icons.Rounded.CloudSync, contentDescription = null)
            Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.sync_guide_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.sync_guide_folders), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.sync_guide_share), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun FolderRow(
    icon: ImageVector,
    color: Color,
    title: String,
    isSet: Boolean,
    label: String?,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconDisc(icon, color)
            Column(Modifier.padding(horizontal = 14.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (isSet) label ?: stringResource(R.string.sync_folder_set) else stringResource(R.string.sync_folder_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.align(Alignment.End)) {
            if (isSet) TextButton(onClear) { Text(stringResource(R.string.sync_clear)) }
            TextButton(onPick) { Text(stringResource(if (isSet) R.string.device_change else R.string.sync_choose)) }
        }
    }
}

@Composable
private fun TrainingSection(settings: AppSettings, actions: SettingsActions, open: (SettingsDialog) -> Unit) {
    val zones = settings.hrZones
    val signal = LocalSignalColors.current
    SectionTitle(stringResource(R.string.settings_training), Modifier.padding(top = 14.dp))
    ContentCard {
        LinkRow(
            stringResource(R.string.zones_title),
            stringResource(R.string.zones_summary, zones.lt1Bpm, zones.lt2Bpm),
        ) { open(SettingsDialog.ZONES) }
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(signal.zone1, signal.zone2, signal.zone3).forEach {
                Box(Modifier.weight(1f).height(6.dp).background(it, CircleShape))
            }
        }
        RowDivider()
        SwitchRow(
            stringResource(R.string.auto_lap_title),
            stringResource(R.string.auto_lap_hint),
            settings.autoLapEnabled,
            actions.setAutoLap,
        )
        RowDivider()
        if (settings.ftmsAddress == null) {
            SettingsRow(stringResource(R.string.incline_dialog_title), stringResource(R.string.incline_no_treadmill))
        } else {
            LinkRow(
                stringResource(R.string.incline_dialog_title),
                inclineProfileLabel(settings.inclineProfileFor(settings.ftmsAddress)),
            ) { open(SettingsDialog.INCLINE) }
        }
    }
}

@Composable
private fun DiagnosticsSection(settings: AppSettings, actions: SettingsActions) {
    SectionTitle(stringResource(R.string.settings_diagnostics), Modifier.padding(top = 14.dp))
    ContentCard {
        SwitchRow(
            stringResource(R.string.diagnostics_toggle),
            stringResource(R.string.diagnostics_hint),
            settings.diagnosticLoggingEnabled,
            actions.setDiagnostics,
        )
        Text(
            stringResource(R.string.diagnostics_privacy),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Row(Modifier.align(Alignment.End).padding(horizontal = 8.dp, vertical = 4.dp)) {
            TextButton(actions.clearDiagnostics) { Text(stringResource(R.string.diagnostics_clear)) }
            TextButton(actions.shareDiagnostics) { Text(stringResource(R.string.diagnostics_share)) }
        }
    }
}

@Composable
private fun RowDivider() =
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun SettingsRow(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing()
    }
}

@Composable
private fun LinkRow(title: String, text: String, onClick: () -> Unit) =
    SettingsRow(title, text, Modifier.clickable(role = Role.Button, onClick = onClick)) {
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

@Composable
private fun SwitchRow(title: String, text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingsRow(title, text, Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        Switch(checked, onCheckedChange = null)
    }

/** Null unless both values form valid zones. */
internal fun parseZones(lt1: String, lt2: String): HrZoneConfig? {
    val first = lt1.toIntOrNull() ?: return null
    val second = lt2.toIntOrNull() ?: return null
    return if (first >= 30 && first < second && second <= 230) HrZoneConfig(first, second) else null
}

@Composable
private fun ZonesDialog(current: HrZoneConfig, onSave: (HrZoneConfig) -> Unit, onDismiss: () -> Unit) {
    var lt1 by rememberSaveable { mutableStateOf(current.lt1Bpm.toString()) }
    var lt2 by rememberSaveable { mutableStateOf(current.lt2Bpm.toString()) }
    val zones = parseZones(lt1, lt2)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.zones_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.zones_text))
                BpmField(lt1, stringResource(R.string.zones_lt1), zones == null) { lt1 = it }
                BpmField(lt2, stringResource(R.string.zones_lt2), zones == null) { lt2 = it }
                Text(
                    stringResource(R.string.zones_rule),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (zones == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { zones?.let(onSave) }, enabled = zones != null) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun BpmField(value: String, label: String, isError: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
    value = value,
    onValueChange = { text -> onChange(text.filter(Char::isDigit).take(3)) },
    label = { Text(label) },
    suffix = { Text(stringResource(R.string.unit_bpm)) },
    isError = isError,
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    modifier = Modifier.fillMaxWidth(),
)

@Composable
private fun LanguageDialog(current: AppLanguage, onSelect: (AppLanguage) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_app_language)) },
        text = {
            Column(Modifier.selectableGroup()) {
                AppLanguage.entries.forEach { language ->
                    RadioRow(stringResource(language.label), null, language == current) { onSelect(language) }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
