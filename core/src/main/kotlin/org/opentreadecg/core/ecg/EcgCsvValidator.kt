package org.opentreadecg.core.ecg

import java.io.File
import java.io.Reader
import java.nio.charset.StandardCharsets

data class EcgValidation(val sampleCount: Long, val firstUnixNs: Long, val lastUnixNs: Long)

object EcgCsvValidator {
    private val partName = Regex("""(.+)-([1-9][0-9]*)\.csv""")
    private val decimal = Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""")
    private data class Part(val file: File, val groupName: String, val number: Int)

    fun validate(files: Iterable<File>): EcgValidation {
        val named = files.map { file ->
            val match = requireNotNull(partName.matchEntire(file.name)) { "Invalid ECG part name" }
            Part(file, match.groupValues[1], match.groupValues[2].toInt())
        }
        require(named.isNotEmpty())
        val prefix = named.minBy { it.groupName.length }.groupName
        val extraGroup = Regex(Regex.escape(prefix) + "_g([2-9]|[1-9][0-9]+)")
        fun groupNumber(part: Part): Int = if (part.groupName == prefix) 1 else
            requireNotNull(extraGroup.matchEntire(part.groupName)) { "Mixed ECG sessions" }.groupValues[1].toInt()
        val parts = named.sortedWith(compareBy(::groupNumber, Part::number))
        var group = 1
        var number = 0
        var count = 0L
        var first = 0L
        var last = 0L
        for (part in parts) {
            require(part.file.length() <= MAX_PART_BYTES)
            val partGroup = groupNumber(part)
            val sameGroup = group == partGroup
            if (!sameGroup) {
                require(number > 0 && partGroup == group + 1)
                group = partGroup
                number = 0
            }
            require(part.number == ++number)
            var lineNumber = 0
            val decoder = StandardCharsets.UTF_8.newDecoder()
            java.io.InputStreamReader(part.file.inputStream(), decoder).use { reader ->
                readLines(reader) { line ->
                    if (lineNumber++ == 0) {
                        require(line == CSV_HEADER.dropLast(1)) { "Invalid CSV header" }
                    } else {
                        val fields = line.split(',', limit = 5)
                        require(fields.size == 5)
                        val stamp = fields[0].toLong()
                        require(decimal.matches(fields[1]) && fields[1].toDouble().isFinite())
                        for (i in 2..3) {
                            if (fields[i].isNotEmpty()) {
                                require(decimal.matches(fields[i]))
                                val value = fields[i].toDouble()
                                require(value.isFinite() && value > 0)
                            }
                        }
                        validateMarker(fields[4])
                        if (count == 0L) first = stamp else {
                            require(stamp > last)
                            if (sameGroup && lineNumber == 2) {
                                require(Math.subtractExact(stamp, last) <= CONTINUITY_NS)
                            }
                        }
                        last = stamp
                        count++
                    }
                }
            }
            require(lineNumber >= 2) { "Empty ECG part" }
        }
        return EcgValidation(count, first, last)
    }

    // The writer normalizes embedded line breaks. Only a literal LF ends a physical row.
    private fun readLines(reader: Reader, consume: (String) -> Unit) {
        val chars = CharArray(8192)
        val line = StringBuilder()
        while (true) {
            val length = reader.read(chars)
            if (length < 0) break
            for (i in 0 until length) {
                when (val c = chars[i]) {
                    '\n' -> { consume(line.toString()); line.setLength(0) }
                    '\r' -> throw IllegalArgumentException("Unexpected CR")
                    else -> line.append(c)
                }
            }
        }
        require(line.isEmpty()) { "Incomplete final ECG row" }
    }

    private fun validateMarker(field: String) {
        if (!field.startsWith('"')) {
            require('"' !in field && ',' !in field)
            return
        }
        require(field.length >= 2 && field.last() == '"')
        var i = 1
        while (i < field.lastIndex) {
            if (field[i++] == '"') {
                require(i < field.lastIndex && field[i] == '"')
                i++
            }
        }
    }
}
