package org.opentreadecg.app.ble.ftms

import org.opentreadecg.core.ftms.FtmsPacketAssembler
import org.opentreadecg.core.ftms.FtmsTreadmillParser
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.ftms.InclineScaleProfile

private const val PACE_FLAGS = 0x60 // bits 5 and 6
private const val LEGACY_STREAK = 3

/**
 * Decodes one treadmill's notifications. Some older consoles send 1-byte pace fields; after three
 * consecutive pace packets that only fit that layout, the decoder switches to it for good.
 * Not thread safe.
 */
class FtmsStreamDecoder(profile: InclineScaleProfile = InclineScaleProfile.Standard) {
    var profile: InclineScaleProfile = profile
        set(value) {
            if (field == value) return
            field = value
            rebuild()
        }

    var legacySingleBytePace = false
        private set

    private var legacyStreak = 0
    private lateinit var parser: FtmsTreadmillParser
    private lateinit var assembler: FtmsPacketAssembler

    init {
        rebuild()
    }

    private fun rebuild() {
        parser = FtmsTreadmillParser(profile, legacySingleBytePace)
        assembler = FtmsPacketAssembler(parser)
    }

    fun accept(packet: ByteArray, monotonicMs: Long): FtmsTreadmillReading? {
        if (!legacySingleBytePace && packet.isNotEmpty() && packet[0].toInt() and PACE_FLAGS != 0) {
            val onlyFitsLegacy = parser.parse(packet) == null && parser.parseWithLegacyPaceFallback(packet) != null
            legacyStreak = if (onlyFitsLegacy) legacyStreak + 1 else 0
            if (legacyStreak >= LEGACY_STREAK) {
                legacySingleBytePace = true
                rebuild()
            }
        }
        return assembler.accept(packet, monotonicMs)
    }

    fun onDisconnect() = assembler.onDisconnect()
}
