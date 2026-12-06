package org.opentreadecg.core.fit

import java.io.ByteArrayOutputStream

const val FIT_EPOCH_OFFSET_SEC = 631065600L
internal fun fitTime(unixSec: Long) = (unixSec - FIT_EPOCH_OFFSET_SEC).coerceAtLeast(0)

internal fun ByteArrayOutputStream.little(value: Long, width: Int) {
    repeat(width) { write((value ushr (8 * it)).toInt()) }
}

internal fun crc16(bytes: ByteArray, length: Int): Int {
    var crc = 0
    for (i in 0 until length) {
        crc = crc xor (bytes[i].toInt() and 255)
        repeat(8) { crc = if (crc and 1 == 1) (crc ushr 1) xor 0xa001 else crc ushr 1 }
    }
    return crc
}

internal enum class Base(val code: Int, val size: Int, val invalid: Long, val min: Long, val max: Long) {
    ENUM(0x00, 1, 0xff, 0, 254),
    UINT8(0x02, 1, 0xff, 0, 254),
    SINT16(0x83, 2, 0x7fff, -32768, 32766),
    UINT16(0x84, 2, 0xffff, 0, 65534),
    UINT32(0x86, 4, 0xffffffffL, 0, 0xfffffffeL),
    UINT32Z(0x8c, 4, 0, 1, 0xffffffffL),
}
