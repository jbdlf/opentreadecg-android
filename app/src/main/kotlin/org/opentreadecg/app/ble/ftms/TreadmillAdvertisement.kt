package org.opentreadecg.app.ble.ftms

private val treadmillName = Regex(
    "treadmill|esteira|matrix|vision|horizon|jht|technogym|precor|life ?fitness|nordic ?track|proform|" +
        "sole|bowflex|kingsmith|walking ?pad|\\brun",
    RegexOption.IGNORE_CASE,
)

/**
 * Accepts devices advertising FTMS, or known treadmill names that omit it from the advertisement.
 * FTMS service data, when present, says which machine it is: byte 0 bit 0 marks the machine type as
 * available and byte 1 bit 0 means treadmill. That excludes bikes and rowers.
 */
internal fun isTreadmillAdvertisement(name: String?, advertisesFtms: Boolean, ftmsServiceData: ByteArray?): Boolean {
    if (ftmsServiceData != null && ftmsServiceData.size >= 3 && ftmsServiceData[0].toInt() and 1 != 0) {
        return ftmsServiceData[1].toInt() and 1 != 0
    }
    return advertisesFtms || (name != null && treadmillName.containsMatchIn(name))
}
