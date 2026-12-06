package org.opentreadecg.app.ble.ftms

import org.opentreadecg.core.ftms.FtmsPacketAssembler
import org.opentreadecg.core.ftms.FtmsTreadmillParser
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.ftms.InclineScaleProfile

private const val PACE_FLAGS = 0x60 // bits 5 and 6
private const val LEGACY_STREAK = 3

/**
 * Decodes one treadmill's notifications.
 *
 * Standard FTMS 1.0.1 2-byte pace decoding ALWAYS takes precedence on every packet. Older
 * consoles sending 1-byte pace fields are decoded via an exact-length fallback only when
 * standard decoding fails and three consecutive pace packets fit the 1-byte layout exactly.
 * Detection state resets on disconnect. Not thread safe.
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
    private lateinit var standardParser: FtmsTreadmillParser
    private lateinit var standardAssembler: FtmsPacketAssembler
    private lateinit var legacyParser: FtmsTreadmillParser
    private lateinit var legacyAssembler: FtmsPacketAssembler

    init {
        rebuild()
    }

    private fun rebuild() {
        standardParser = FtmsTreadmillParser(profile, legacySingleBytePace = false)
        standardAssembler = FtmsPacketAssembler(standardParser)
        legacyParser = FtmsTreadmillParser(profile, legacySingleBytePace = true)
        legacyAssembler = FtmsPacketAssembler(legacyParser)
    }

    fun accept(packet: ByteArray, monotonicMs: Long): FtmsTreadmillReading? {
        val standardParsed = standardParser.parse(packet)
        if (standardParsed != null) {
            // A valid standard packet always wins and resets legacy evidence.
            legacyStreak = 0
            legacySingleBytePace = false
            legacyAssembler.onDisconnect()
            return standardAssembler.accept(packet, monotonicMs)
        }

        val hasPaceFlags = packet.isNotEmpty() && (packet[0].toInt() and PACE_FLAGS) != 0
        if (hasPaceFlags && standardParser.parseWithLegacyPaceFallback(packet) != null) {
            if (!legacySingleBytePace) {
                legacyStreak++
                if (legacyStreak >= LEGACY_STREAK) {
                    legacySingleBytePace = true
                }
            }
            if (legacySingleBytePace) {
                standardAssembler.onDisconnect()
                return legacyAssembler.accept(packet, monotonicMs)
            }
            // Still gathering evidence; clear standard assembler so truncated packets do not linger.
            standardAssembler.onDisconnect()
            return null
        }

        // Malformed or truncated packet: clear pending fragments and streak.
        legacyStreak = 0
        standardAssembler.onDisconnect()
        legacyAssembler.onDisconnect()
        return null
    }

    fun onDisconnect() {
        legacySingleBytePace = false
        legacyStreak = 0
        standardAssembler.onDisconnect()
        legacyAssembler.onDisconnect()
    }
}
