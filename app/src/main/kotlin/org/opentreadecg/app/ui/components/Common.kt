package org.opentreadecg.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.opentreadecg.app.R
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.ui.theme.LocalSignalColors
import org.opentreadecg.app.ui.theme.tabular
import org.opentreadecg.app.ui.warningText
import org.opentreadecg.core.export.ExportStatus

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = true,
) {
    Row(
        modifier.clip(CircleShape).background(color.copy(alpha = 0.13f)).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showDot) Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun connectionColor(state: BleConnectionState): Color = when (state) {
    BleConnectionState.CONNECTED -> LocalSignalColors.current.positive
    BleConnectionState.CONNECTING, BleConnectionState.RECONNECTING -> LocalSignalColors.current.caution
    BleConnectionState.DISCONNECTED -> LocalSignalColors.current.neutral
    BleConnectionState.ERROR -> MaterialTheme.colorScheme.error
}

/** [status] is null for a session without files. */
@Composable
fun ExportStatusPill(status: ExportStatus?, modifier: Modifier = Modifier, @StringRes failedText: Int = R.string.export_failed) {
    val signal = LocalSignalColors.current
    when (status) {
        null -> StatusPill(stringResource(R.string.export_no_files), signal.neutral, modifier)
        ExportStatus.LOCAL_ONLY -> StatusPill(stringResource(R.string.export_local_only), signal.neutral, modifier)
        ExportStatus.EXPORTING -> StatusPill(stringResource(R.string.export_exporting), signal.treadmill, modifier)
        ExportStatus.EXPORTED -> StatusPill(stringResource(R.string.export_exported), signal.positive, modifier)
        ExportStatus.FAILED -> StatusPill(stringResource(failedText), MaterialTheme.colorScheme.error, modifier)
    }
}

/** A measured value that shrinks rather than wraps when space or font scale is tight. */
@Composable
fun ReadoutText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = color),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = style.fontSize, stepSize = 1.sp),
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp).semantics { heading() },
    )
}

@Composable
fun ContentCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(content = content)
    }
}

/** Icon on a soft disc in the color of what it stands for. */
@Composable
fun IconDisc(icon: ImageVector, color: Color, modifier: Modifier = Modifier) {
    Disc(color, modifier) { Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp)) }
}

@Composable
fun Disc(color: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.size(40.dp).background(color.copy(alpha = 0.13f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The combined mode shows both of its sensors. */
@Composable
fun ModeIcon(mode: RecordingMode, color: Color) {
    val heart = Icons.Rounded.MonitorHeart
    val runner = Icons.AutoMirrored.Rounded.DirectionsRun
    Box(Modifier.size(24.dp)) {
        if (mode == RecordingMode.H10_AND_TREADMILL) {
            Icon(heart, contentDescription = null, Modifier.size(14.dp).align(Alignment.TopStart), color)
            Icon(runner, contentDescription = null, Modifier.size(15.dp).align(Alignment.BottomEnd), color)
        } else {
            Icon(if (mode.usesH10) heart else runner, contentDescription = null, Modifier.size(24.dp), color)
        }
    }
}

@Composable
fun WarningBanner(warningKey: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WarningAmber, contentDescription = null)
            Text(
                text = stringResource(warningText(warningKey)),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 12.dp),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_dismiss))
            }
        }
    }
}

/** An informative card with one action. */
@Composable
fun PromptCard(
    icon: ImageVector,
    title: String,
    text: String,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 6.dp)) {
            Icon(icon, contentDescription = null)
            Column(Modifier.padding(start = 14.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.align(Alignment.End),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                ) { Text(action) }
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismiss: String = stringResource(R.string.action_cancel),
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    )
}
