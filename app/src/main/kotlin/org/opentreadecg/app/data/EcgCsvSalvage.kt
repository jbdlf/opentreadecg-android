package org.opentreadecg.app.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

private const val HEADER = "UNIX Timestamp,ECG,HR,RR,Marker"
private const val MAX_LINE_BYTES = 8192

internal data class SalvagedCsv(val rows: Long, val validBytes: Long, val firstNs: Long, val lastNs: Long)

/** Repairs the tail of an ECG CSV part whose writer died before closing it. */
internal object EcgCsvSalvage {
    private val partName = Regex("""(.+?)(?:_g([0-9]+))?-([0-9]+)\.csv""")
    private val decimalPattern = Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""")

    /** Numeric order across continuity groups and parts, so `-10.csv` follows `-9.csv`. */
    val partOrder: Comparator<File> = compareBy<File>(
        { partName.matchEntire(it.name)?.groupValues?.get(2)?.toIntOrNull() ?: 1 },
        { partName.matchEntire(it.name)?.groupValues?.get(3)?.toIntOrNull() ?: 0 },
    )

    /**
     * Finds the longest prefix of complete, contract-valid rows with strictly increasing int64
     * timestamps. Rows past [trustedBytes] are strictly verified for UTF-8, numeric validity
     * (finite ECG, positive finite HR/RR), and RFC 4180 marker quoting.
     */
    fun scan(file: File, trustedBytes: Long): SalvagedCsv {
        val line = ByteArray(MAX_LINE_BYTES)
        var length = 0
        var offset = 0L
        var validBytes = 0L
        var headerSeen = false
        var rows = 0L
        var firstNs = 0L
        var lastNs = 0L
        val chunk = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                for (i in 0 until read) {
                    val byte = chunk[i]
                    offset++
                    if (byte != '\n'.code.toByte()) {
                        if (length == MAX_LINE_BYTES) return SalvagedCsv(rows, validBytes, firstNs, lastNs)
                        line[length++] = byte
                        continue
                    }
                    if (!headerSeen) {
                        val decodedHeader = decodeStrictUtf8(line, length)
                        if (decodedHeader != HEADER) return SalvagedCsv(0, 0, 0, 0)
                        headerSeen = true
                    } else {
                        val stamp = validateContractRow(line, length)
                        val valid = stamp != null && (rows == 0L || stamp > lastNs)
                        if (!valid && offset > trustedBytes) return SalvagedCsv(rows, validBytes, firstNs, lastNs)
                        if (stamp != null) {
                            if (rows == 0L) firstNs = stamp
                            lastNs = stamp
                        }
                        rows++
                    }
                    validBytes = offset
                    length = 0
                }
            }
        }
        return SalvagedCsv(rows, validBytes, firstNs, lastNs)
    }

    /** Truncates [file] to its last valid row and syncs it. Returns null after deleting an empty part. */
    fun repair(file: File, trustedBytes: Long): SalvagedCsv? {
        val result = scan(file, trustedBytes)
        if (result.rows == 0L) {
            file.delete()
            return null
        }
        RandomAccessFile(file, "rw").use {
            if (it.length() != result.validBytes) it.setLength(result.validBytes)
            it.fd.sync()
        }
        return result
    }

    private fun decodeStrictUtf8(bytes: ByteArray, length: Int): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, 0, length))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    /** Validates one CSV row against the exact `:core` EcgCsvValidator contract. */
    private fun validateContractRow(line: ByteArray, length: Int): Long? {
        val text = decodeStrictUtf8(line, length) ?: return null
        if ('\r' in text || '\u0000' in text) return null
        val fields = parseRfc4180Row(text) ?: return null
        if (fields.size != 5) return null
        val stamp = fields[0].toLongOrNull() ?: return null
        val ecg = parseFiniteDecimal(fields[1]) ?: return null
        if (!ecg.isFinite()) return null
        if (fields[2].isNotEmpty()) {
            val hr = parseFiniteDecimal(fields[2]) ?: return null
            if (hr <= 0.0) return null
        }
        if (fields[3].isNotEmpty()) {
            val rr = parseFiniteDecimal(fields[3]) ?: return null
            if (rr <= 0.0) return null
        }
        return stamp
    }

    private fun parseFiniteDecimal(text: String): Double? {
        if (!decimalPattern.matches(text)) return null
        val value = text.toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() }
    }

    private fun parseRfc4180Row(row: String): List<String>? {
        val fields = ArrayList<String>(5)
        var i = 0
        val n = row.length
        while (true) {
            if (i < n && row[i] == '"') {
                i++
                val sb = StringBuilder()
                var closed = false
                while (i < n) {
                    val ch = row[i++]
                    if (ch == '"') {
                        if (i < n && row[i] == '"') {
                            sb.append('"')
                            i++
                        } else {
                            closed = true
                            break
                        }
                    } else {
                        sb.append(ch)
                    }
                }
                if (!closed) return null
                fields += sb.toString()
                if (i == n) return fields
                if (row[i] != ',') return null
                i++
            } else {
                val start = i
                while (i < n && row[i] != ',') {
                    if (row[i] == '"') return null
                    i++
                }
                fields += row.substring(start, i)
                if (i == n) return fields
                i++
            }
            if (fields.size > 5) return null
        }
    }
}
