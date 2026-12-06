package org.opentreadecg.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.opentreadecg.app.R
import org.opentreadecg.app.model.SessionMetadata
import org.opentreadecg.app.ui.Formatting
import org.opentreadecg.app.ui.aggregateExportStatus
import org.opentreadecg.app.ui.components.ContentCard
import org.opentreadecg.app.ui.components.Disc
import org.opentreadecg.app.ui.components.ExportStatusPill
import org.opentreadecg.app.ui.components.ModeIcon
import org.opentreadecg.app.ui.localizedDateTime
import org.opentreadecg.app.ui.modeTitle
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.app.ui.theme.tabular

@Composable
fun HistoryScreen(
    sessions: List<SessionMetadata>,
    onOpen: (SessionMetadata) -> Unit,
    onShare: (SessionMetadata) -> Unit,
    contentPadding: PaddingValues,
) {
    Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = MaxContentWidth),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.history_title),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp).semantics { heading() },
                )
            }
            if (sessions.isEmpty()) item { EmptyHistory() }
            items(sessions, key = { it.sessionId }) { session ->
                SessionCard(session, { onOpen(session) }, { onShare(session) })
            }
        }
    }
}

@Composable
private fun EmptyHistory() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Rounded.MonitorHeart,
            contentDescription = null,
            tint = LocalSignalColors.current.ecg,
            modifier = Modifier.size(56.dp),
        )
        Text(
            stringResource(R.string.history_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            stringResource(R.string.history_empty_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun SessionCard(session: SessionMetadata, onOpen: () -> Unit, onShare: () -> Unit) {
    val signal = LocalSignalColors.current
    val mode = session.mode
    val facts = listOfNotNull(
        Formatting.duration(session.timerMs),
        if (mode.usesTreadmill) {
            stringResource(R.string.value_km, Formatting.distanceKm(session.distanceM))
        } else {
            stringResource(R.string.value_samples, Formatting.count(session.sampleCount))
        },
        session.avgHrBpm?.takeIf { mode.usesH10 }?.let { stringResource(R.string.value_avg_bpm, it) },
    )
    ContentCard {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.history_open), onClick = onOpen)
                .padding(start = 16.dp, top = 14.dp, end = 4.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color = if (mode.usesH10) signal.ecg else signal.treadmill
            Disc(color, Modifier.align(Alignment.Top)) { ModeIcon(mode, color) }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(localizedDateTime(session.startEpochMs), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(modeTitle(mode)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    // Wraps between facts, never inside one.
                    facts.joinToString("  ·  ") { it.replace(' ', '\u00A0') },
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    modifier = Modifier.padding(top = 4.dp),
                )
                ExportStatusPill(
                    aggregateExportStatus(session.artifacts),
                    Modifier.padding(top = 8.dp),
                    failedText = R.string.export_needs_retry,
                )
            }
            if (session.artifacts.isNotEmpty()) {
                IconButton(onShare) {
                    Icon(
                        Icons.Rounded.Share,
                        stringResource(R.string.share_to_apps),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
