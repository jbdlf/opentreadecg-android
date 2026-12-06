package org.opentreadecg.app.model

import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.HrZoneConfig

data class AppSettings(
    val h10DeviceId: String? = null,
    val h10DeviceName: String? = null,
    val ftmsAddress: String? = null,
    val ftmsName: String? = null,
    /** Keyed by treadmill Bluetooth address. Treadmills without an entry use [InclineScaleProfile.Standard]. */
    val inclineProfiles: Map<String, InclineScaleProfile> = emptyMap(),
    val hrZones: HrZoneConfig = HrZoneConfig(140, 165),
    val autoLapEnabled: Boolean = true,
    val autoLapDistanceM: Double = 1000.0,
    val ecgSafTreeUri: String? = null,
    val ecgSafFolderLabel: String? = null,
    val fitSafTreeUri: String? = null,
    val fitSafFolderLabel: String? = null,
    val autoExportOnFinish: Boolean = true,
    val diagnosticLoggingEnabled: Boolean = false,
    val disclaimerAccepted: Boolean = false,
) {
    fun inclineProfileFor(address: String?): InclineScaleProfile =
        address?.let(inclineProfiles::get) ?: InclineScaleProfile.Standard
}
