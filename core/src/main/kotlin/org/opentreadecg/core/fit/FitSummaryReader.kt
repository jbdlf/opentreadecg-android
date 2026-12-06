package org.opentreadecg.core.fit

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Field numbers and unscaled values from FIT message definitions. Invalid sentinels decode to null. */
data class FitMessage(val globalNumber: Int, val fields: Map<Int, Long?>)
data class ParsedFitSummary(val messages: List<FitMessage>) {
    val session = messages.single { it.globalNumber == 18 }
    val laps = messages.filter { it.globalNumber == 19 }
    val records = messages.filter { it.globalNumber == 20 }
    val distanceM = session.fields[9]?.div(100.0)
    val timerMs = session.fields[8]
    val totalAscentM = session.fields[22]
    val totalDescentM = session.fields[23]
    val caloriesKcal = session.fields[11]
}

object FitSummaryReader {
    private data class Field(val id: Int, val size: Int, val type: Base?)
    private data class Definition(val global: Int, val order: ByteOrder, val fields: List<Field>)
    private fun ByteBuffer.u8() = get().toInt() and 255
    private fun ByteBuffer.u16() = short.toInt() and 65535

    fun read(file: File): ParsedFitSummary = read(file.readBytes())

    fun read(bytes: ByteArray): ParsedFitSummary {
        require(bytes.size >= 16)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.u8() == 14 && b.u8() ushr 4 == 2)
        b.short // profile version
        require(b.int == bytes.size - 16)
        require(b.int == 0x5449462e) { "Missing FIT signature" }
        require(b.u16() == crc16(bytes, 12)) { "FIT header CRC mismatch" }
        val end = bytes.size - 2
        require((b.getShort(end).toInt() and 65535) == crc16(bytes, end)) { "FIT file CRC mismatch" }
        b.limit(end)
        val definitions = mutableMapOf<Int, Definition>()
        val messages = mutableListOf<FitMessage>()
        while (b.hasRemaining()) {
            val header = b.u8()
            require(header and 0xb0 == 0) { "Unsupported FIT record header" }
            val local = header and 15
            if (header and 0x40 != 0) {
                b.get() // reserved
                val architecture = b.u8()
                require(architecture in 0..1)
                val order = if (architecture == 0) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
                val global = b.order(order).u16()
                val fields = List(b.u8()) {
                    val id = b.u8()
                    val size = b.u8()
                    val code = b.u8()
                    Field(id, size, Base.entries.find { it.code == code })
                }
                definitions[local] = Definition(global, order, fields)
            } else {
                val def = requireNotNull(definitions[local])
                b.order(def.order)
                val values = mutableMapOf<Int, Long?>()
                for (field in def.fields) {
                    val base = field.type
                    if (base == null || base.size != field.size) {
                        b.position(b.position() + field.size)
                        continue
                    }
                    val value = when (base) {
                        Base.ENUM, Base.UINT8 -> b.u8().toLong()
                        Base.SINT16 -> b.short.toLong()
                        Base.UINT16 -> b.u16().toLong()
                        Base.UINT32, Base.UINT32Z -> b.int.toLong() and 0xffffffffL
                    }
                    values[field.id] = value.takeUnless { it == base.invalid }
                }
                messages += FitMessage(def.global, values)
            }
        }
        return ParsedFitSummary(messages)
    }
}
