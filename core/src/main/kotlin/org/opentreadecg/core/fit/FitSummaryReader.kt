package org.opentreadecg.core.fit

import java.io.File
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FitFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** Field numbers and unscaled values from FIT message definitions. Invalid sentinels decode to null. */
data class FitMessage(val globalNumber: Int, val fields: Map<Int, Long?>)
data class ParsedFitSummary(val messages: List<FitMessage>) {
    val session = messages.singleOrNull { it.globalNumber == 18 }
        ?: throw FitFormatException("FIT file must contain exactly one session message")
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
        try {
            if (bytes.size < 16) throw FitFormatException("FIT file truncated")
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (b.u8() != 14 || b.u8() ushr 4 != 2) throw FitFormatException("Unsupported FIT header")
            b.short // profile version
            if (b.int != bytes.size - 16) throw FitFormatException("FIT data size mismatch")
            if (b.int != 0x5449462e) throw FitFormatException("Missing FIT signature")
            if (b.u16() != crc16(bytes, 12)) throw FitFormatException("FIT header CRC mismatch")
            val end = bytes.size - 2
            if ((b.getShort(end).toInt() and 65535) != crc16(bytes, end)) {
                throw FitFormatException("FIT file CRC mismatch")
            }
            b.limit(end)
            val definitions = mutableMapOf<Int, Definition>()
            val messages = mutableListOf<FitMessage>()
            while (b.hasRemaining()) {
                val header = b.u8()
                if (header and 0xb0 != 0) throw FitFormatException("Unsupported FIT record header")
                val local = header and 15
                if (header and 0x40 != 0) {
                    b.get() // reserved
                    val architecture = b.u8()
                    if (architecture !in 0..1) throw FitFormatException("Invalid FIT architecture")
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
                    val def = definitions[local] ?: throw FitFormatException("Undefined FIT local message $local")
                    b.order(def.order)
                    val values = mutableMapOf<Int, Long?>()
                    for (field in def.fields) {
                        val base = field.type
                        if (base == null || base.size != field.size) {
                            if (b.remaining() < field.size) throw FitFormatException("Truncated FIT field")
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
        } catch (e: FitFormatException) {
            throw e
        } catch (e: BufferUnderflowException) {
            throw FitFormatException("Truncated FIT payload", e)
        } catch (e: IllegalArgumentException) {
            throw FitFormatException(e.message ?: "Invalid FIT file", e)
        }
    }
}
