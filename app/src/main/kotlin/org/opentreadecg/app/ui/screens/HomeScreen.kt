package org.opentreadecg.app.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.opentreadecg.app.R
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.DeviceKind
import org.opentreadecg.app.model.LiveRecordingSnapshot
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.ui.BluetoothStatus
import org.opentreadecg.app.ui.components.ContentCard
import org.opentreadecg.app.ui.components.IconDisc
import org.opentreadecg.app.ui.components.ModeIcon
import org.opentreadecg.app.ui.components.PromptCard
import org.opentreadecg.app.ui.components.SectionTitle
import org.opentreadecg.app.ui.components.StatusPill
import org.opentreadecg.app.ui.components.WarningBanner
import org.opentreadecg.app.ui.components.connectionColor
import org.opentreadecg.app.ui.connectionLabel
import org.opentreadecg.app.ui.inclineProfileLabel
import org.opentreadecg.app.ui.modeSubtitle
import org.opentreadecg.app.ui.modeTitle
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.ftms.suggestProfileForDeviceName

/** Widest comfortable reading width on tablets and in landscape. */
internal val MaxContentWidth = 640.dp

class HomeActions(
    val selectMode: (RecordingMode) -> Unit,
    val scan: (DeviceKind) -> Unit,
    val editIncline: () -> Unit,
    val applyIncline: (InclineScaleProfile) -> Unit,
    val resolveBluetooth: () -> Unit,
    val dismissWarning: () -> Unit,
    val start: () -> Unit,
)

@Composable
fun HomeScreen(
    mode: RecordingMode,
    settings: AppSettings,
    live: LiveRecordingSnapshot,
    bluetooth: BluetoothStatus,
    starting: Boolean,
    actions: HomeActions,
    contentPadding: PaddingValues,
) {
    val missingDevice = (mode.usesH10 && settings.h10DeviceId == null) ||
        (mode.usesTreadmill && settings.ftmsAddress == null)
    Column(
        Modifier.fillMaxSize().padding(contentPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .widthIn(max = MaxContentWidth)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.home_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp).semantics { heading() },
            )
            live.warningKey?.let { WarningBanner(it, actions.dismissWarning) }
            BluetoothCard(bluetooth, actions.resolveBluetooth)
            ModeSelector(mode, actions.selectMode)
            SectionTitle(stringResource(R.string.home_sensors), Modifier.padding(top = 8.dp))
            if (mode.usesH10) H10Card(settings, live, bluetooth, actions)
            if (mode.usesTreadmill) TreadmillCard(settings, live, bluetooth, actions)
        }
        StartBar(
            hint = when {
                bluetooth != BluetoothStatus.READY -> stringResource(R.string.start_hint_bluetooth)
                missingDevice -> stringResource(R.string.start_hint_pair)
                else -> null
            },
            starting = starting,
            onStart = actions.start,
        )
    }
}

@Composable
private fun StartBar(hint: String?, starting: Boolean, onStart: () -> Unit) {
    Column(
        Modifier.widthIn(max = MaxContentWidth).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Button(
            onClick = onStart,
            enabled = hint == null && !starting,
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        ) {
            Icon(Icons.Rounded.FiberManualRecord, contentDescription = null)
            Text(
                stringResource(if (starting) R.string.start_starting else R.string.start_recording),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

@Composable
private fun BluetoothCard(status: BluetoothStatus, onResolve: () -> Unit) {
    when (status) {
        BluetoothStatus.READY -> Unit
        BluetoothStatus.PERMISSION_NEEDED -> PromptCard(
            Icons.Rounded.Bluetooth,
            stringResource(R.string.permission_title),
            stringResource(R.string.permission_text),
            stringResource(R.string.permission_allow),
            onResolve,
        )
        BluetoothStatus.BLOCKED_IN_SETTINGS -> PromptCard(
            Icons.Rounded.Bluetooth,
            stringResource(R.string.permission_title),
            stringResource(R.string.permission_blocked_text),
            stringResource(R.string.permission_open_settings),
            onResolve,
        )
        BluetoothStatus.TURNED_OFF -> PromptCard(
            Icons.Rounded.BluetoothDisabled,
            stringResource(R.string.bluetooth_off_title),
            stringResource(R.string.bluetooth_off_text),
            stringResource(R.string.bluetooth_turn_on),
            onResolve,
        )
    }
}

@Composable
private fun ModeSelector(selected: RecordingMode, onSelect: (RecordingMode) -> Unit) {
    ContentCard {
        Column(Modifier.selectableGroup().padding(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RecordingMode.entries.forEach { mode -> ModeRow(mode, mode == selected) { onSelect(mode) } }
        }
    }
}

@Composable
private fun ModeRow(mode: RecordingMode, selected: Boolean, onSelect: () -> Unit) {
    val background by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        label = "mode",
    )
    Surface(
        color = background,
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeIcon(mode, LocalContentColor.current)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(stringResource(modeTitle(mode)), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(modeSubtitle(mode)), style = MaterialTheme.typography.bodyMedium)
            }
            RadioButton(selected, onClick = null)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun H10Card(
    settings: AppSettings,
    live: LiveRecordingSnapshot,
    bluetooth: BluetoothStatus,
    actions: HomeActions,
) {
    val signal = LocalSignalColors.current
    val paired = settings.h10DeviceId != null
    DeviceCard(
        icon = Icons.Rounded.MonitorHeart,
        color = signal.ecg,
        title = stringResource(R.string.device_h10),
        kind = stringResource(R.string.device_h10_kind),
        name = if (paired) settings.h10DeviceName ?: settings.h10DeviceId else null,
        canScan = bluetooth == BluetoothStatus.READY,
        onScan = { actions.scan(DeviceKind.POLAR_H10) },
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusPill(stringResource(connectionLabel(live.h10State)), connectionColor(live.h10State))
            if (live.h10State == BleConnectionState.CONNECTED) {
                live.heartRateBpm?.let {
                    StatusPill(stringResource(R.string.value_bpm, it), signal.ecg, showDot = false)
                }
                live.h10BatteryPct?.let {
                    StatusPill(
                        stringResource(R.string.value_battery, it),
                        if (it <= LOW_BATTERY_PCT) signal.caution else signal.neutral,
                        showDot = false,
                    )
                }
                if (live.h10ContactSupported && live.h10ContactStatus != null) {
                    if (live.h10ContactStatus) {
                        StatusPill(stringResource(R.string.contact_good), signal.positive, showDot = false)
                    } else {
                        StatusPill(stringResource(R.string.contact_none), signal.caution, showDot = false)
                    }
                }
            }
        }
    }
}

internal const val LOW_BATTERY_PCT = 20

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TreadmillCard(
    settings: AppSettings,
    live: LiveRecordingSnapshot,
    bluetooth: BluetoothStatus,
    actions: HomeActions,
) {
    val address = settings.ftmsAddress
    val profile = settings.inclineProfileFor(address)
    // Offered until the user has made any choice for this treadmill.
    val suggestion = suggestProfileForDeviceName(settings.ftmsName).takeIf { address !in settings.inclineProfiles }
    DeviceCard(
        icon = Icons.AutoMirrored.Rounded.DirectionsRun,
        color = LocalSignalColors.current.treadmill,
        title = stringResource(R.string.device_treadmill),
        kind = stringResource(R.string.device_treadmill_kind),
        name = if (address != null) settings.ftmsName ?: address else null,
        canScan = bluetooth == BluetoothStatus.READY,
        onScan = { actions.scan(DeviceKind.FTMS_TREADMILL) },
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill(stringResource(connectionLabel(live.ftmsState)), connectionColor(live.ftmsState))
            AssistChip(
                onClick = actions.editIncline,
                label = { Text(stringResource(R.string.incline_badge, inclineProfileLabel(profile))) },
                leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
        if (suggestion != null) {
            AssistChip(
                onClick = { actions.applyIncline(suggestion) },
                label = { Text(stringResource(R.string.incline_use_suggested, inclineProfileLabel(suggestion))) },
                leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
    }
}

/** [details] is shown only for a paired device, which has a [name]. */
@Composable
private fun DeviceCard(
    icon: ImageVector,
    color: Color,
    title: String,
    kind: String,
    name: String?,
    canScan: Boolean,
    onScan: () -> Unit,
    details: @Composable ColumnScope.() -> Unit,
) {
    ContentCard {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconDisc(icon, color)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    name ?: title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (name == null) stringResource(R.string.device_not_paired) else kind,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (name == null) {
                FilledTonalButton(onScan, Modifier.padding(end = 8.dp), enabled = canScan) {
                    Text(stringResource(R.string.device_scan))
                }
            } else {
                TextButton(onScan, enabled = canScan) { Text(stringResource(R.string.device_change)) }
            }
        }
        if (name != null) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = details,
            )
        }
    }
}
