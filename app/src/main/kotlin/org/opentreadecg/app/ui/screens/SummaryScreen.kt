package org.opentreadecg.app.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.opentreadecg.app.R
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.model.SessionArtifact
import org.opentreadecg.app.model.SessionMetadata
import org.opentreadecg.app.ui.Formatting
import org.opentreadecg.app.ui.components.ConfirmDialog
import org.opentreadecg.app.ui.components.ContentCard
import org.opentreadecg.app.ui.components.ExportStatusPill
import org.opentreadecg.app.ui.components.IconDisc
import org.opentreadecg.app.ui.components.PromptCard
import org.opentreadecg.app.ui.components.SectionTitle
import org.opentreadecg.app.ui.exportErrorText
import org.opentreadecg.app.ui.folderUri
import org.opentreadecg.app.ui.localizedDateTime
import org.opentreadecg.app.ui.localizedTime
import org.opentreadecg.app.ui.markerLabel
import org.opentreadecg.app.ui.modeTitle
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.app.ui.theme.Readout
import org.opentreadecg.app.ui.theme.tabular
import org.opentreadecg.core.export.ExportStatus
import org.opentreadecg.core.export.ExportTargetType

class SummaryActions(
    val back: () -> Unit,
    val export: (SessionArtifact) -> Unit,
    val changeFolder: (ExportTargetType) -> Unit,
    /** Shares every file when given null. */
    val share: (SessionArtifact?) -> Unit,
    val openSync: () -> Unit,
    val delete: () -> Unit,
)

/** [session] is null while history is still loading. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SummaryScreen(session: SessionMetadata?, settings: AppSettings, actions: SummaryActions) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.summary_title)) },
                navigationIcon = {
                    IconButton(actions.back) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (session != null) {
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.summary_delete))
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (session == null) return@Scaffold
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .widthIn(max = MaxContentWidth)
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SummaryHeader(session)
                SummaryMetrics(session)
                FilesSection(session, settings, actions)
                MarkersSection(session)
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.delete_title),
            text = stringResource(R.string.delete_text),
            confirm = stringResource(R.string.delete_confirm),
            onConfirm = {
                confirmDelete = false
                actions.delete()
            },
            onDismiss = { confirmDelete = false },
            destructive = true,
        )
    }
}

@Composable
private fun SummaryHeader(session: SessionMetadata) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
        Text(Formatting.duration(session.timerMs), style = Readout.large)
        Text(
            stringResource(modeTitle(session.mode)),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            localizedDateTime(session.startEpochMs),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private class SummaryMetric(val label: String, val value: String, val unit: String? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryMetrics(session: SessionMetadata) {
    val mode = session.mode
    val metrics = buildList {
        if (mode.usesTreadmill) {
            val pace = Formatting.averagePaceSecPerKm(session.timerMs, session.distanceM)
            val meters = stringResource(R.string.unit_m)
            add(
                SummaryMetric(
                    stringResource(R.string.metric_distance),
                    Formatting.distanceKm(session.distanceM),
                    stringResource(R.string.unit_km),
                ),
            )
            add(
                SummaryMetric(
                    stringResource(R.string.metric_avg_pace),
                    Formatting.pace(pace),
                    stringResource(R.string.unit_min_km),
                ),
            )
            add(SummaryMetric(stringResource(R.string.metric_ascent), Formatting.whole(session.totalAscentM), meters))
            add(SummaryMetric(stringResource(R.string.metric_descent), Formatting.whole(session.totalDescentM), meters))
            add(
                SummaryMetric(
                    stringResource(R.string.metric_calories),
                    Formatting.whole(session.caloriesKcal),
                    stringResource(R.string.unit_kcal),
                ),
            )
            add(SummaryMetric(stringResource(R.string.metric_laps), session.lapCount.toString()))
        }
        if (mode.usesH10) {
            val bpm = stringResource(R.string.unit_bpm)
            add(
                SummaryMetric(
                    stringResource(R.string.metric_avg_hr),
                    session.avgHrBpm?.toString() ?: Formatting.NO_VALUE,
                    bpm,
                ),
            )
            add(
                SummaryMetric(
                    stringResource(R.string.metric_max_hr),
                    session.maxHrBpm?.toString() ?: Formatting.NO_VALUE,
                    bpm,
                ),
            )
            add(SummaryMetric(stringResource(R.string.metric_ecg_samples), Formatting.count(session.sampleCount)))
        }
    }
    ContentCard {
        FlowRow(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            maxItemsInEachRow = 2,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            metrics.forEach { metric ->
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(
                        metric.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row {
                        Text(metric.value, style = Readout.small, modifier = Modifier.alignByBaseline())
                        if (metric.unit != null) {
                            Text(
                                metric.unit,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp).alignByBaseline(),
                            )
                        }
                    }
                }
            }
            if (metrics.size % 2 != 0) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun FilesSection(session: SessionMetadata, settings: AppSettings, actions: SummaryActions) {
    SectionTitle(stringResource(R.string.summary_files), Modifier.padding(top = 8.dp))
    if (session.artifacts.isEmpty()) {
        ContentCard {
            Text(
                stringResource(R.string.summary_no_files),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }
    Button(
        onClick = { actions.share(null) },
        shape = CircleShape,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Icon(Icons.Rounded.Share, contentDescription = null, Modifier.size(20.dp))
        Text(
            stringResource(if (session.artifacts.size == 1) R.string.share_to_apps else R.string.share_all),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
    ContentCard {
        session.artifacts.forEachIndexed { index, artifact ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            ArtifactRow(artifact, actions)
        }
    }
    val missingFolder = session.artifacts.map { it.export.targetType }.distinct().any { settings.folderUri(it) == null }
    if (missingFolder) {
        PromptCard(
            Icons.Rounded.CloudSync,
            stringResource(R.string.sync_tip_title),
            stringResource(R.string.sync_tip_text),
            stringResource(R.string.sync_tip_action),
            actions.openSync,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtifactRow(artifact: SessionArtifact, actions: SummaryActions) {
    val signal = LocalSignalColors.current
    val type = artifact.export.targetType
    val status = artifact.export.status
    val isEcg = type == ExportTargetType.ECG_CSV
    Column(Modifier.padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isEcg) {
                IconDisc(Icons.Rounded.MonitorHeart, signal.ecg)
            } else {
                IconDisc(Icons.AutoMirrored.Rounded.DirectionsRun, signal.treadmill)
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    stringResource(if (isEcg) R.string.file_ecg else R.string.file_fit),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    artifact.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                Formatter.formatShortFileSize(LocalContext.current, artifact.byteSize),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        if (status == ExportStatus.FAILED) {
            Text(
                stringResource(exportErrorText(artifact.export.lastError)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp, end = 8.dp),
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            ExportStatusPill(status)
            Spacer(Modifier.weight(1f))
            if (status == ExportStatus.FAILED) {
                TextButton(onClick = { actions.changeFolder(type) }) { Text(stringResource(R.string.export_change_folder)) }
            }
            TextButton(onClick = { actions.export(artifact) }, enabled = status != ExportStatus.EXPORTING) {
                Text(
                    stringResource(
                        when (status) {
                            ExportStatus.LOCAL_ONLY, ExportStatus.EXPORTING -> R.string.export_action
                            ExportStatus.EXPORTED -> R.string.export_again
                            ExportStatus.FAILED -> R.string.export_retry
                        },
                    ),
                )
            }
            IconButton(onClick = { actions.share(artifact) }) {
                Icon(
                    Icons.Rounded.Share,
                    stringResource(R.string.share_to_apps),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun MarkersSection(session: SessionMetadata) {
    if (session.markers.isEmpty()) return
    SectionTitle(stringResource(R.string.summary_markers), Modifier.padding(top = 8.dp))
    ContentCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            session.markers.forEach { marker ->
                Row {
                    Text(
                        markerLabel(marker.text),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Text(
                        localizedTime(marker.epochMs),
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
