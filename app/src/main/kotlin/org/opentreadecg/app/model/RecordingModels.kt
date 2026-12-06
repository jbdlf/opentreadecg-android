package org.opentreadecg.app.model

import kotlinx.serialization.Serializable
import org.opentreadecg.core.ftms.InclineScaleProfile

@Serializable
enum class RecordingMode(val usesH10: Boolean, val usesTreadmill: Boolean) {
    H10_ONLY(usesH10 = true, usesTreadmill = false),
    H10_AND_TREADMILL(usesH10 = true, usesTreadmill = true),
    TREADMILL_ONLY(usesH10 = false, usesTreadmill = true),
}

enum class BleConnectionState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, ERROR }

enum class DeviceKind { POLAR_H10, FTMS_TREADMILL }

/** [id] is the Polar device id for an H10 and the Bluetooth address for a treadmill. */
data class ScannedDevice(
    val id: String,
    val name: String,
    val rssi: Int,
    val kind: DeviceKind,
    val suggestedInclineProfile: InclineScaleProfile? = null,
)
