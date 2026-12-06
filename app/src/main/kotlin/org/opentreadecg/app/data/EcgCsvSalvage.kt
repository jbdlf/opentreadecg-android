package org.opentreadecg.app.data

import java.io.File
import java.io.RandomAccessFile

private const val HEADER = "UNIX Timestamp,ECG,HR,RR,Marker"
private const val MAX_LINE_BYTES = 8192

internal data class SalvagedCsv(val rows: Long, val validBytes: Long, val firstNs: Long, val lastNs: Long)

/** Repairs the tail of an ECG CSV part whose writer died before closing it. */
internal object EcgCsvSalvage {
    private val partName = Regex("""(.+?)(?:_g([0-9]+))?-([0-9]+)\.csv""")

    /** Numeric order across continuity groups and parts, so `-10.csv` follows `-9.csv`. */
    val partOrder: Comparator<File> = compareBy<File>(
        { partName.matchEntire(it.name)?.groupValues?.get(2)?.toIntOrNull() ?: 1 },
        { partName.matchEntire(it.name)?.groupValues?.get(3)?.toIntOrNull() ?: 0 },
    )

    /**
     * Finds the longest prefix of complete, well-formed rows with increasing timestamps. After power
     * loss the unsynced tail may hold zero-filled blocks, not just a short line, so rows past
     * [trustedBytes] are checked. Rows up to [trustedBytes] were synced and are never cut.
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
                        if (String(line, 0, length, Charsets.UTF_8) != HEADER) return SalvagedCsv(0, 0, 0, 0)
                        headerSeen = true
                    } else {
                        val stamp = rowTimestamp(line, length)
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

    private fun rowTimestamp(line: ByteArray, length: Int): Long? {
        var commas = 0
        var stamp = 0L
        var fieldLength = 0
        for (i in 0 until length) {
            val c = line[i].toInt()
            if (c in 0..31) return null
            if (commas < 4 && c == ','.code) {
                if (commas < 2 && fieldLength == 0) return null
                commas++
                fieldLength = 0
                continue
            }
            fieldLength++
            when (commas) {
                0 -> {
                    if (c !in '0'.code..'9'.code || fieldLength > 19) return null
                    stamp = stamp * 10 + (c - '0'.code)
                }
                1, 2, 3 -> if (c !in '0'.code..'9'.code && c != '.'.code && c != '-'.code) return null
            }
        }
        return stamp.takeIf { commas == 4 && it > 0 }
    }
}
