package org.opentreadecg.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.opentreadecg.app.R
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.model.RecordingWarnings
import org.opentreadecg.app.model.SessionArtifact
import org.opentreadecg.core.export.ExportStatus
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.HrZone

/**
 * One-tap markers. [recordedText] goes into the files and is never translated, so recordings stay
 * comparable whatever the phone's language. The screen shows [label].
 */
enum class QuickMarker(val recordedText: String, @param:StringRes val label: Int) {
    SUPINE("Supine", R.string.marker_supine),
    STANDING("Standing", R.string.marker_standing),
    EFFORT_START("Effort Start", R.string.marker_effort_start),
    EFFORT_END("Effort End", R.string.marker_effort_end),
}

@Composable
fun markerLabel(recordedText: String): String =
    QuickMarker.entries.find { it.recordedText == recordedText }?.let { stringResource(it.label) } ?: recordedText

@StringRes
fun warningText(key: String): Int = when (key) {
    RecordingWarnings.STORAGE_ERROR -> R.string.warning_storage_error
    RecordingWarnings.ECG_STORAGE_ERROR -> R.string.warning_ecg_storage_error
    RecordingWarnings.ECG_LIMIT_REACHED -> R.string.warning_ecg_limit_reached
    RecordingWarnings.FINALIZE_FAILED -> R.string.warning_finalize_failed
    RecordingWarnings.DEVICE_NOT_CONFIGURED -> R.string.warning_device_not_configured
    RecordingWarnings.SERVICE_START_FAILED -> R.string.warning_service_start_failed
    else -> R.string.warning_unknown
}

@StringRes
fun modeTitle(mode: RecordingMode): Int = when (mode) {
    RecordingMode.H10_ONLY -> R.string.mode_h10_title
    RecordingMode.H10_AND_TREADMILL -> R.string.mode_both_title
    RecordingMode.TREADMILL_ONLY -> R.string.mode_treadmill_title
}

@StringRes
fun modeSubtitle(mode: RecordingMode): Int = when (mode) {
    RecordingMode.H10_ONLY -> R.string.mode_h10_subtitle
    RecordingMode.H10_AND_TREADMILL -> R.string.mode_both_subtitle
    RecordingMode.TREADMILL_ONLY -> R.string.mode_treadmill_subtitle
}

@StringRes
fun connectionLabel(state: BleConnectionState): Int = when (state) {
    BleConnectionState.DISCONNECTED -> R.string.connection_disconnected
    BleConnectionState.CONNECTING -> R.string.connection_connecting
    BleConnectionState.CONNECTED -> R.string.connection_connected
    BleConnectionState.RECONNECTING -> R.string.connection_reconnecting
    BleConnectionState.ERROR -> R.string.connection_error
}

@StringRes
fun zoneLabel(zone: HrZone): Int = when (zone) {
    HrZone.Z1 -> R.string.zone_1
    HrZone.Z2 -> R.string.zone_2
    HrZone.Z3 -> R.string.zone_3
}

@Composable
fun inclineProfileLabel(profile: InclineScaleProfile): String = when (profile) {
    InclineScaleProfile.Standard -> stringResource(R.string.incline_standard)
    InclineScaleProfile.MatrixVision15Pct -> stringResource(R.string.incline_matrix)
    is InclineScaleProfile.Custom ->
        stringResource(R.string.incline_custom_value, Formatting.factor(profile.factor))
}

@StringRes
fun exportErrorText(code: String?): Int = when (code) {
    "permission_revoked", "destination_missing" -> R.string.export_error_folder
    "local_file_missing" -> R.string.export_error_local_missing
    "name_mismatch" -> R.string.export_error_name
    "interrupted" -> R.string.export_error_interrupted
    else -> R.string.export_error_generic
}

/** One status for a whole session, or null when it produced no files. */
fun aggregateExportStatus(artifacts: List<SessionArtifact>): ExportStatus? {
    val statuses = artifacts.map { it.export.status }
    return when {
        statuses.isEmpty() -> null
        ExportStatus.EXPORTING in statuses -> ExportStatus.EXPORTING
        ExportStatus.FAILED in statuses -> ExportStatus.FAILED
        statuses.all { it == ExportStatus.EXPORTED } -> ExportStatus.EXPORTED
        else -> ExportStatus.LOCAL_ONLY
    }
}

/** Dates do follow the app language. */
@Composable
fun localizedDateTime(epochMs: Long): String = format(
    epochMs,
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT),
)

@Composable
fun localizedTime(epochMs: Long): String =
    format(epochMs, DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM))

@Composable
private fun format(epochMs: Long, formatter: DateTimeFormatter): String = formatter
    .withLocale(LocalConfiguration.current.locales[0])
    .withZone(ZoneId.systemDefault())
    .format(Instant.ofEpochMilli(epochMs))
