package org.opentreadecg.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SignalCellularAlt1Bar
import androidx.compose.material.icons.rounded.SignalCellularAlt2Bar
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withTimeoutOrNull
import org.opentreadecg.app.R
import org.opentreadecg.app.model.DeviceKind
import org.opentreadecg.app.model.ScannedDevice
import org.opentreadecg.app.ui.inclineProfileLabel
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.core.ftms.InclineScaleProfile

private const val SCAN_DURATION_MS = 30_000L
private const val STRONG_RSSI = -65
private const val MEDIUM_RSSI = -80

enum class ScanStatus { SCANNING, STOPPED, FAILED }

/**
 * [onSelect] receives an incline profile only when the user took the suggestion, so a newly paired
 * treadmill otherwise stays on the standard scale.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScanSheet(
    kind: DeviceKind,
    scan: () -> Flow<ScannedDevice>,
    onSelect: (ScannedDevice, InclineScaleProfile?) -> Unit,
    onDismiss: () -> Unit,
) {
    val devices = remember { mutableStateListOf<ScannedDevice>() }
    var status by remember { mutableStateOf(ScanStatus.SCANNING) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(kind, attempt) {
        status = ScanStatus.SCANNING
        var failed = false
        withTimeoutOrNull(SCAN_DURATION_MS) {
            scan().catch { failed = true }.collect { found ->
                // Devices keep their place in the list, so a row never moves away from a finger.
                val index = devices.indexOfFirst { it.id == found.id }
                if (index < 0) devices += found else devices[index] = found
            }
        }
        status = if (failed) ScanStatus.FAILED else ScanStatus.STOPPED
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        DeviceScanContent(kind, devices, status, onRetry = { attempt++ }, onSelect)
    }
}

@Composable
fun DeviceScanContent(
    kind: DeviceKind,
    devices: List<ScannedDevice>,
    status: ScanStatus,
    onRetry: () -> Unit,
    onSelect: (ScannedDevice, InclineScaleProfile?) -> Unit,
) {
    val isH10 = kind == DeviceKind.POLAR_H10
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
        Text(
            stringResource(if (isH10) R.string.scan_title_h10 else R.string.scan_title_treadmill),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            stringResource(if (isH10) R.string.scan_hint_h10 else R.string.scan_hint_treadmill),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )
        if (status == ScanStatus.SCANNING) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.weight(1f, fill = false).heightIn(min = 120.dp).padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(devices, key = { it.id }) { device -> DeviceRow(device, onSelect) }
            if (devices.isEmpty()) {
                item {
                    Text(
                        stringResource(
                            when (status) {
                                ScanStatus.SCANNING -> R.string.scan_searching
                                ScanStatus.STOPPED -> R.string.scan_none_found
                                ScanStatus.FAILED -> R.string.scan_failed
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
            }
        }
        if (status != ScanStatus.SCANNING) {
            FilledTonalButton(onRetry, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(stringResource(R.string.scan_again))
            }
        }
    }
}

@Composable
private fun DeviceRow(device: ScannedDevice, onSelect: (ScannedDevice, InclineScaleProfile?) -> Unit) {
    val isH10 = device.kind == DeviceKind.POLAR_H10
    val signal = LocalSignalColors.current
    ContentCard {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.scan_pair)) { onSelect(device, null) }
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isH10) {
                IconDisc(Icons.Rounded.MonitorHeart, signal.ecg)
            } else {
                IconDisc(Icons.AutoMirrored.Rounded.DirectionsRun, signal.treadmill)
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    device.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!device.name.contains(device.id, ignoreCase = true)) {
                    Text(
                        device.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SignalStrength(device.rssi)
        }
        device.suggestedInclineProfile?.let { profile ->
            AssistChip(
                onClick = { onSelect(device, profile) },
                label = { Text(stringResource(R.string.scan_pair_with_profile, inclineProfileLabel(profile))) },
                leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null) },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun SignalStrength(rssi: Int) {
    val (icon, label) = when {
        rssi >= STRONG_RSSI -> Icons.Rounded.SignalCellularAlt to R.string.signal_strong
        rssi >= MEDIUM_RSSI -> Icons.Rounded.SignalCellularAlt2Bar to R.string.signal_medium
        else -> Icons.Rounded.SignalCellularAlt1Bar to R.string.signal_weak
    }
    Icon(icon, contentDescription = stringResource(label), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
