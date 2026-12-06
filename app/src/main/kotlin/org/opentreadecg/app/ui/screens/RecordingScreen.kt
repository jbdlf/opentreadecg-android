package org.opentreadecg.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.opentreadecg.app.R
import org.opentreadecg.app.ble.polar.EcgRingBuffer
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.LiveRecordingSnapshot
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.ui.Formatting
import org.opentreadecg.app.ui.QuickMarker
import org.opentreadecg.app.ui.components.ConfirmDialog
import org.opentreadecg.app.ui.components.EcgWaveform
import org.opentreadecg.app.ui.components.ReadoutText
import org.opentreadecg.app.ui.components.StatusPill
import org.opentreadecg.app.ui.components.WarningBanner
import org.opentreadecg.app.ui.components.connectionColor
import org.opentreadecg.app.ui.connectionLabel
import org.opentreadecg.app.ui.localizedTime
import org.opentreadecg.app.ui.markerLabel
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.app.ui.theme.Readout
import org.opentreadecg.app.ui.theme.tabular
import org.opentreadecg.app.ui.zoneLabel
import org.opentreadecg.core.workout.HrZone
import org.opentreadecg.core.workout.WorkoutState

private enum class RecordingDialog { LEAVE, FINISH, MARKER }

private const val MAX_MARKER_LENGTH = 80
private const val FINISH_TIMEOUT_MS = 15_000L

class RecordingActions(
    val pause: () -> Unit,
    val resume: () -> Unit,
    val lap: () -> Unit,
    val finish: () -> Unit,
    val addMarker: (String) -> Unit,
    val dismissWarning: () -> Unit,
    val continueInBackground: () -> Unit,
)

@Composable
fun RecordingScreen(
    live: LiveRecordingSnapshot,
    mode: RecordingMode,
    ecgBuffer: EcgRingBuffer,
    /** Null when automatic laps are off. */
    autoLapDistanceM: Double?,
    actions: RecordingActions,
) {
    var dialog by rememberSaveable { mutableStateOf<RecordingDialog?>(null) }
    var ecgExpanded by rememberSaveable { mutableStateOf(mode == RecordingMode.H10_ONLY) }
    var finishRequested by remember { mutableStateOf(false) }
    val saving = finishRequested || live.workoutState == WorkoutState.FINISHED

    LaunchedEffect(finishRequested) {
        // Gives the controls back if the request was lost.
        if (finishRequested) {
            delay(FINISH_TIMEOUT_MS)
            finishRequested = false
        }
    }
    BackHandler { if (!saving) dialog = RecordingDialog.LEAVE }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding()) {
            Column(Modifier.fillMaxSize()) {
                RecordingHeader(live, mode, ecgExpanded) { ecgExpanded = !ecgExpanded }
                live.warningKey?.let {
                    WarningBanner(it, actions.dismissWarning, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    if (maxWidth >= 600.dp && mode.usesH10) {
                        Row(Modifier.fillMaxSize()) {
                            ScrollingPane(Modifier.weight(1f)) {
                                EcgPane(live, ecgBuffer, if (ecgExpanded) 260.dp else 156.dp)
                                MarkerBar(live, actions.addMarker) { dialog = RecordingDialog.MARKER }
                            }
                            ScrollingPane(Modifier.weight(1f)) {
                                if (mode.usesTreadmill) {
                                    TreadmillConsole(live, true, autoLapDistanceM)
                                } else {
                                    HeartConsole(live)
                                }
                            }
                        }
                    } else {
                        ScrollingPane(Modifier.fillMaxSize()) {
                            if (mode.usesH10) {
                                val heights = if (mode.usesTreadmill) 132.dp to 280.dp else 180.dp to 300.dp
                                EcgPane(live, ecgBuffer, if (ecgExpanded) heights.second else heights.first)
                            }
                            if (mode.usesTreadmill) {
                                TreadmillConsole(live, mode.usesH10, autoLapDistanceM)
                            } else {
                                HeartConsole(live)
                            }
                            if (mode.usesH10) MarkerBar(live, actions.addMarker) { dialog = RecordingDialog.MARKER }
                        }
                    }
                }
                Controls(live.workoutState, mode, !saving, actions) { dialog = RecordingDialog.FINISH }
            }
            if (saving) SavingOverlay()
        }
    }

    when (dialog.takeUnless { saving }) {
        null -> Unit
        RecordingDialog.LEAVE -> LeaveDialog(
            onBackground = {
                dialog = null
                actions.continueInBackground()
            },
            onFinish = { dialog = RecordingDialog.FINISH },
            onStay = { dialog = null },
        )
        RecordingDialog.FINISH -> ConfirmDialog(
            title = stringResource(R.string.finish_title),
            text = stringResource(R.string.finish_text),
            confirm = stringResource(R.string.finish_confirm),
            dismiss = stringResource(R.string.finish_keep_recording),
            onConfirm = {
                dialog = null
                finishRequested = true
                actions.finish()
            },
            onDismiss = { dialog = null },
        )
        RecordingDialog.MARKER -> CustomMarkerDialog(
            onAdd = {
                dialog = null
                actions.addMarker(it)
            },
            onDismiss = { dialog = null },
        )
    }
}

@Composable
private fun ScrollingPane(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun RecordingHeader(
    live: LiveRecordingSnapshot,
    mode: RecordingMode,
    ecgExpanded: Boolean,
    onToggleEcg: () -> Unit,
) {
    val paused = live.workoutState == WorkoutState.PAUSED
    val signal = LocalSignalColors.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                Formatting.duration(live.timerMs),
                style = Readout.medium,
                color = if (paused) signal.caution else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
            )
            Text(
                if (paused) {
                    stringResource(R.string.state_paused_elapsed, Formatting.duration(live.elapsedMs))
                } else {
                    stringResource(R.string.state_recording)
                },
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = if (paused) signal.caution else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(
            Modifier.weight(1f).padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (mode.usesH10) {
                val battery = live.h10BatteryPct
                val noContact = live.h10ContactSupported && live.h10ContactStatus == false
                StatusPill(
                    when {
                        noContact -> stringResource(R.string.pill_h10_no_contact)
                        battery != null && live.h10SignalFresh -> stringResource(R.string.pill_h10_battery, battery)
                        else -> stringResource(R.string.pill_h10, stringResource(connectionLabel(live.h10State)))
                    },
                    if (noContact || (battery != null && battery <= LOW_BATTERY_PCT)) {
                        signal.caution
                    } else {
                        connectionColor(live.h10State)
                    },
                )
            }
            if (mode.usesTreadmill) {
                StatusPill(
                    if (live.ftmsState == BleConnectionState.CONNECTED) {
                        stringResource(R.string.pill_treadmill_ok)
                    } else {
                        stringResource(R.string.pill_treadmill, stringResource(connectionLabel(live.ftmsState)))
                    },
                    connectionColor(live.ftmsState),
                )
            }
        }
        if (mode.usesH10) {
            IconButton(onToggleEcg) {
                Icon(
                    if (ecgExpanded) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                    stringResource(if (ecgExpanded) R.string.ecg_collapse else R.string.ecg_expand),
                )
            }
        } else {
            Spacer(Modifier.size(8.dp))
        }
    }
}

@Composable
private fun EcgPane(live: LiveRecordingSnapshot, buffer: EcgRingBuffer, height: Dp) {
    EcgWaveform(
        buffer = buffer,
        signalFresh = live.h10SignalFresh,
        noSkinContact = live.h10ContactSupported && live.h10ContactStatus == false,
        height = height,
    )
}

/** Calm view for resting recordings: heart rate first, then the raw beat-to-beat numbers. */
@Composable
private fun HeartConsole(live: LiveRecordingSnapshot) {
    val color = live.hrZone?.let { LocalSignalColors.current.zone(it) } ?: MaterialTheme.colorScheme.onSurface
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            ReadoutText(
                live.heartRateBpm?.toString() ?: Formatting.NO_VALUE,
                Readout.hero,
                Modifier.weight(1f, fill = false).alignByBaseline(),
            )
            Text(
                stringResource(R.string.unit_bpm),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp).alignByBaseline(),
            )
        }
        ZonePill(live.hrZone, color)
    }
    TileRow {
        MetricTile(
            stringResource(R.string.metric_rr),
            Formatting.rr(live.latestRrMs),
            stringResource(R.string.unit_ms),
            style = Readout.small,
        )
        MetricTile(stringResource(R.string.metric_rr_count), Formatting.count(live.rrCount.toLong()), style = Readout.small)
        MetricTile(stringResource(R.string.metric_ecg_samples), Formatting.count(live.ecgSampleCount), style = Readout.small)
    }
}

@Composable
private fun ZonePill(zone: HrZone?, color: Color) {
    if (zone == null) {
        StatusPill(stringResource(R.string.zone_waiting), LocalSignalColors.current.neutral)
    } else {
        StatusPill(stringResource(zoneLabel(zone)), color)
    }
}

@Composable
private fun TreadmillConsole(live: LiveRecordingSnapshot, showHeartRate: Boolean, autoLapDistanceM: Double?) {
    if (showHeartRate) CombinedMetrics(live) else TreadmillMetrics(live)
    LapTile(live, autoLapDistanceM)
}

@Composable
private fun CombinedMetrics(live: LiveRecordingSnapshot) {
    val signal = LocalSignalColors.current
    val zoneColor = live.hrZone?.let(signal::zone) ?: MaterialTheme.colorScheme.onSurface
    TileRow {
        MetricTile(
            stringResource(R.string.metric_speed),
            Formatting.speed(live.speedKmh),
            stringResource(R.string.unit_kmh),
            color = signal.treadmill,
        )
        MetricTile(
            stringResource(R.string.metric_pace),
            Formatting.pace(live.paceSecPerKm),
            stringResource(R.string.unit_min_km),
            color = signal.treadmill,
        )
    }
    TileRow {
        MetricTile(
            stringResource(R.string.metric_heart_rate),
            live.heartRateBpm?.toString() ?: Formatting.NO_VALUE,
            stringResource(R.string.unit_bpm),
            support = live.hrZone?.let { stringResource(zoneLabel(it)) }.orEmpty(),
            color = zoneColor,
            supportColor = zoneColor,
        )
        MetricTile(
            stringResource(R.string.metric_distance),
            Formatting.distanceKm(live.distanceM),
            stringResource(R.string.unit_km),
            support = "",
        )
    }
    TileRow {
        MetricTile(
            stringResource(R.string.metric_incline),
            Formatting.incline(live.inclinePct),
            stringResource(R.string.unit_percent),
            support = stringResource(R.string.value_ascent, Formatting.whole(live.totalAscentM)),
            style = Readout.small,
        )
        MetricTile(
            stringResource(R.string.metric_calories),
            Formatting.whole(live.caloriesKcal),
            stringResource(R.string.unit_kcal),
            support = "",
            style = Readout.small,
        )
        MetricTile(
            stringResource(R.string.metric_rr),
            Formatting.rr(live.latestRrMs),
            stringResource(R.string.unit_ms),
            support = "",
            style = Readout.small,
        )
    }
}

/** Without ECG there is room for numbers that can be read from a full stride away. */
@Composable
private fun TreadmillMetrics(live: LiveRecordingSnapshot) {
    val treadmill = LocalSignalColors.current.treadmill
    TileRow {
        LargeTile(R.string.metric_speed, R.string.unit_kmh, Formatting.speed(live.speedKmh), treadmill)
        LargeTile(R.string.metric_pace, R.string.unit_min_km, Formatting.pace(live.paceSecPerKm), treadmill)
    }
    TileRow {
        LargeTile(R.string.metric_distance, R.string.unit_km, Formatting.distanceKm(live.distanceM))
        LargeTile(R.string.metric_calories, R.string.unit_kcal, Formatting.whole(live.caloriesKcal))
    }
    TileRow {
        LargeTile(R.string.metric_incline, R.string.unit_percent, Formatting.incline(live.inclinePct))
        LargeTile(R.string.metric_ascent, R.string.unit_m, Formatting.whole(live.totalAscentM))
    }
}

@Composable
private fun TileRow(content: @Composable RowScope.() -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** The unit sits beside the label, which leaves the whole width to the number. */
@Composable
private fun RowScope.LargeTile(
    @StringRes label: Int,
    @StringRes unit: Int,
    value: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
) = MetricTile(
    stringResource(R.string.metric_with_unit, stringResource(label), stringResource(unit)),
    value,
    style = Readout.extraLarge,
    color = color,
    verticalPadding = 18.dp,
)

@Composable
private fun RowScope.MetricTile(
    label: String,
    value: String,
    unit: String? = null,
    /** An empty string keeps the line, so tiles in a row stay the same height. */
    support: String? = null,
    style: TextStyle = Readout.large,
    color: Color = MaterialTheme.colorScheme.onSurface,
    supportColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    verticalPadding: Dp = 10.dp,
) {
    // A value that had to shrink still takes a full line, plus the descent of the unit beside it.
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() } + 4.dp
    Column(
        Modifier
            .weight(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 14.dp, vertical = verticalPadding),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.heightIn(min = lineHeight)) {
            ReadoutText(value, style, Modifier.weight(1f, fill = false).alignByBaseline(), color)
            if (unit != null) {
                Text(
                    unit,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 4.dp).alignByBaseline(),
                )
            }
        }
        if (support != null) {
            Text(
                support,
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = supportColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LapTile(live: LiveRecordingSnapshot, autoLapDistanceM: Double?) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.lap_number, live.currentLapNumber),
                style = MaterialTheme.typography.titleMedium.tabular(),
                modifier = Modifier.weight(1f),
            )
            Text(
                if (autoLapDistanceM == null) {
                    stringResource(R.string.lap_distance, Formatting.distanceKm(live.currentLapDistanceM))
                } else {
                    stringResource(
                        R.string.lap_progress,
                        Formatting.distanceKm(live.currentLapDistanceM),
                        Formatting.distanceKm(autoLapDistanceM),
                    )
                },
                style = MaterialTheme.typography.titleMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (autoLapDistanceM != null) {
            LinearProgressIndicator(
                progress = { (live.currentLapDistanceM / autoLapDistanceM).toFloat().coerceIn(0f, 1f) },
                color = LocalSignalColors.current.treadmill,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarkerBar(live: LiveRecordingSnapshot, onMarker: (String) -> Unit, onCustom: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuickMarker.entries.forEach { marker ->
                AssistChip(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMarker(marker.recordedText)
                    },
                    label = { Text(stringResource(marker.label), style = MaterialTheme.typography.titleSmall) },
                    modifier = Modifier.heightIn(min = 44.dp),
                )
            }
            AssistChip(
                onClick = onCustom,
                label = { Text(stringResource(R.string.marker_custom), style = MaterialTheme.typography.titleSmall) },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = 44.dp),
            )
        }
        val last = live.recentMarkers.lastOrNull()
        Text(
            if (last == null) {
                stringResource(R.string.marker_hint)
            } else {
                stringResource(R.string.marker_last, markerLabel(last.text), localizedTime(last.epochMs))
            },
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun Controls(
    state: WorkoutState,
    mode: RecordingMode,
    enabled: Boolean,
    actions: RecordingActions,
    onFinish: () -> Unit,
) {
    val paused = state == WorkoutState.PAUSED
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (mode.usesTreadmill) {
            ControlButton(
                Icons.Rounded.Flag,
                stringResource(R.string.control_lap),
                ButtonDefaults.buttonColors(colors.surfaceContainerHighest, colors.onSurface),
                enabled && !paused,
                actions.lap,
            )
        }
        // A resting recording has no pause button, but the notification can still pause it.
        if (paused) {
            ControlButton(
                Icons.Rounded.PlayArrow,
                stringResource(R.string.control_resume),
                ButtonDefaults.buttonColors(),
                enabled,
                actions.resume,
            )
        } else if (mode.usesTreadmill) {
            ControlButton(
                Icons.Rounded.Pause,
                stringResource(R.string.control_pause),
                ButtonDefaults.buttonColors(colors.surfaceContainerHighest, colors.onSurface),
                enabled,
                actions.pause,
            )
        }
        ControlButton(
            Icons.Rounded.Stop,
            stringResource(R.string.control_finish),
            ButtonDefaults.buttonColors(colors.errorContainer, colors.onErrorContainer),
            enabled,
            onFinish,
        )
    }
}

@Composable
private fun RowScope.ControlButton(
    icon: ImageVector,
    label: String,
    colors: ButtonColors,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        colors = colors,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
        modifier = Modifier.weight(1f).heightIn(min = 64.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null)
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
    }
}

@Composable
private fun SavingOverlay() {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background.copy(alpha = 0.88f)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            CircularProgressIndicator()
            Text(stringResource(R.string.state_saving), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun LeaveDialog(onBackground: () -> Unit, onFinish: () -> Unit, onStay: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(stringResource(R.string.leave_title)) },
        text = { Text(stringResource(R.string.leave_text)) },
        confirmButton = { TextButton(onBackground) { Text(stringResource(R.string.leave_background)) } },
        dismissButton = {
            Row {
                TextButton(onFinish) { Text(stringResource(R.string.control_finish)) }
                TextButton(onStay) { Text(stringResource(R.string.leave_stay)) }
            }
        },
    )
}

@Composable
private fun CustomMarkerDialog(onAdd: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.marker_dialog_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_MARKER_LENGTH) },
                label = { Text(stringResource(R.string.marker_dialog_label)) },
                supportingText = { Text(stringResource(R.string.marker_dialog_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onAdd(text) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.marker_dialog_add))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
