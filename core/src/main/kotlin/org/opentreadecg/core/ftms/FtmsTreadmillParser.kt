package org.opentreadecg.core.ftms

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed class InclineScaleProfile {
    abstract val factor: Double

    @Serializable
    @SerialName("standard")
    data object Standard : InclineScaleProfile() {
        override val factor get() = 1.0
    }

    @Serializable
    @SerialName("matrix_vision_15pct")
    data object MatrixVision15Pct : InclineScaleProfile() {
        override val factor get() = 0.15
    }

    @Serializable
    @SerialName("custom")
    data class Custom(override val factor: Double) : InclineScaleProfile() {
        init {
            require(factor in 0.01..5.0)
        }
    }
}

fun suggestProfileForDeviceName(name: String?): InclineScaleProfile? =
    InclineScaleProfile.MatrixVision15Pct.takeIf {
        name != null && listOf("Matrix", "Vision", "JHT").any { name.contains(it, ignoreCase = true) }
    }

@Serializable
data class FtmsTreadmillReading(
    val moreData: Boolean = false,
    val speedKmh: Double? = null,
    val averageSpeedKmh: Double? = null,
    val totalDistanceM: Int? = null,
    val rawInclinePct: Double? = null,
    val inclinePct: Double? = null,
    val rampAngleDegrees: Double? = null,
    val positiveElevationGainM: Double? = null,
    val negativeElevationGainM: Double? = null,
    val instantaneousPaceSecPer500M: Int? = null,
    val averagePaceSecPer500M: Int? = null,
    val totalEnergyKcal: Int? = null,
    val energyPerHourKcal: Int? = null,
    val energyPerMinKcal: Int? = null,
    val treadmillGripHrBpm: Int? = null,
    val metabolicEquivalent: Int? = null,
    val elapsedTimeSec: Int? = null,
    val remainingTimeSec: Int? = null,
    val forceOnBeltN: Int? = null,
    val powerOutputW: Int? = null,
)

class FtmsTreadmillParser(
    val profile: InclineScaleProfile = InclineScaleProfile.Standard,
    val legacySingleBytePace: Boolean = false,
) {
    fun parse(packet: ByteArray): FtmsTreadmillReading? = decode(packet, FtmsTreadmillReading())

    internal fun decode(packet: ByteArray, prior: FtmsTreadmillReading): FtmsTreadmillReading? =
        decodeWithPaceWidth(packet, prior, singleBytePace = legacySingleBytePace, requireExactLength = false)

    /**
     * Parses a packet with strict FTMS 1.0.1 2-byte pace first, falling back to legacy 1-byte
     * pace (0.1 km/min, seen on older Horizon firmwares) only if 2-byte decoding underflows and
     * 1-byte decoding consumes the exact packet length.
     */
    fun parseWithLegacyPaceFallback(packet: ByteArray): FtmsTreadmillReading? =
        parse(packet) ?: decodeWithPaceWidth(
            packet = packet,
            prior = FtmsTreadmillReading(),
            singleBytePace = true,
            requireExactLength = true,
        )

    private fun decodeWithPaceWidth(
        packet: ByteArray,
        prior: FtmsTreadmillReading,
        singleBytePace: Boolean,
        requireExactLength: Boolean,
    ): FtmsTreadmillReading? {
        val bytes = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        fun u8() = bytes.get().toInt() and 0xff
        fun u16() = bytes.short.toInt() and 0xffff
        fun signed() = bytes.short.toInt().takeUnless { it == 0x7fff }
        fun paceField(): Int? = if (singleBytePace) {
            val raw = u8()
            if (raw > 0) (300.0 / raw).roundToInt() else null
        } else {
            u16()
        }
        try {
            val flags = u16()
            fun has(bit: Int) = flags and (1 shl bit) != 0
            val more = has(0)
            val speed = if (more) prior.speedKmh else u16() / 100.0
            val avg = if (has(1)) u16() / 100.0 else prior.averageSpeedKmh
            val distance = if (has(2)) u16() or (u8() shl 16) else prior.totalDistanceM
            val raw = if (has(3)) signed()?.div(10.0) else prior.rawInclinePct
            val reading = FtmsTreadmillReading(
                moreData = more,
                speedKmh = speed,
                averageSpeedKmh = avg,
                totalDistanceM = distance,
                rawInclinePct = raw,
                inclinePct = raw?.times(profile.factor),
                rampAngleDegrees = if (has(3)) signed()?.div(10.0) else prior.rampAngleDegrees,
                positiveElevationGainM = if (has(4)) u16() / 10.0 else prior.positiveElevationGainM,
                negativeElevationGainM = if (has(4)) u16() / 10.0 else prior.negativeElevationGainM,
                instantaneousPaceSecPer500M = if (has(5)) paceField() else prior.instantaneousPaceSecPer500M,
                averagePaceSecPer500M = if (has(6)) paceField() else prior.averagePaceSecPer500M,
                totalEnergyKcal = if (has(7)) u16().takeUnless { it == 65535 } else prior.totalEnergyKcal,
                energyPerHourKcal = if (has(7)) u16().takeUnless { it == 65535 } else prior.energyPerHourKcal,
                energyPerMinKcal = if (has(7)) u8().takeUnless { it == 255 } else prior.energyPerMinKcal,
                treadmillGripHrBpm = if (has(8)) u8().takeIf { it in 1..254 } else prior.treadmillGripHrBpm,
                metabolicEquivalent = if (has(9)) u8() else prior.metabolicEquivalent,
                elapsedTimeSec = if (has(10)) u16() else prior.elapsedTimeSec,
                remainingTimeSec = if (has(11)) u16() else prior.remainingTimeSec,
                forceOnBeltN = if (has(12)) signed() else prior.forceOnBeltN,
                powerOutputW = if (has(12)) signed() else prior.powerOutputW,
            )
            if (requireExactLength && bytes.hasRemaining()) return null
            return reading
        } catch (_: BufferUnderflowException) {
            return null
        }
    }
}

class FtmsPacketAssembler(
    private val parser: FtmsTreadmillParser = FtmsTreadmillParser(),
    private val staleTimeoutMs: Long = 500,
) {
    init {
        require(staleTimeoutMs > 0)
    }

    private var pending: FtmsTreadmillReading? = null
    private var lastFragmentMs = 0L

    fun accept(packet: ByteArray, monotonicMs: Long): FtmsTreadmillReading? {
        val prior = pending?.takeIf { monotonicMs - lastFragmentMs in 0..staleTimeoutMs }
        val merged = parser.decode(packet, prior ?: FtmsTreadmillReading())
        pending = merged?.takeIf { it.moreData }
        lastFragmentMs = monotonicMs
        return merged?.takeUnless { it.moreData }
    }

    fun onDisconnect() {
        pending = null
    }
}
