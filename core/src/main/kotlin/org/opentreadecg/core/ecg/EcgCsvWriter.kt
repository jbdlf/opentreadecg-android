package org.opentreadecg.core.ecg

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Locale
import org.opentreadecg.core.export.sha256Hex

internal const val CSV_HEADER = "UNIX Timestamp,ECG,HR,RR,Marker\n"
internal const val MAX_PART_BYTES = 128_000_000L
internal const val CONTINUITY_NS = 10_000_000_000L
private val headerBytes = CSV_HEADER.toByteArray(Charsets.UTF_8)

data class EcgPart(val file: File, val byteSize: Long, val sha256Hex: String)
data class EcgMarker(val unixNs: Long, val text: String)
data class EcgRecordingResult(
    val parts: List<EcgPart>,
    val sampleCount: Long,
    val durationNs: Long,
    val trailingRrMs: List<Double>,
    val trailingMarkers: List<EcgMarker>,
    val trailingHeartRatesBpm: List<Int>,
)

class EcgCsvWriter(
    private val directory: File,
    private val prefix: String,
    private val maxPartBytes: Long = 64_000_000,
) {
    init {
        require(prefix.isNotBlank() && '/' !in prefix && '\\' !in prefix)
        require(maxPartBytes in (headerBytes.size + 1L)..MAX_PART_BYTES)
        Files.createDirectories(directory.toPath())
    }

    private val rr = ArrayDeque<Double>()
    private val hr = ArrayDeque<Int>()
    private val markers = ArrayDeque<EcgMarker>()
    private val parts = mutableListOf<EcgPart>()
    private var count = 0L
    private var firstNs = 0L
    private var lastNs = 0L
    private var lastSyncNs = 0L
    private var offset = 0L
    private var group = 1
    private var part = 0
    private lateinit var file: File
    private lateinit var stream: FileOutputStream
    private var output: BufferedOutputStream? = null
    private var result: EcgRecordingResult? = null

    fun onHeartRate(bpm: Int, rrs: List<Int> = emptyList(), rrsMs: List<Int> = emptyList()) {
        check(result == null)
        if (bpm > 0) hr.addLast(bpm)
        if (rrs.isEmpty()) rrsMs.filter { it > 0 }.forEach { rr.addLast(it.toDouble()) }
        else rrs.filter { it > 0 }.forEach { rr.addLast(it * 1000.0 / 1024.0) }
    }

    fun addMarker(unixNs: Long, text: String) {
        check(result == null)
        markers.addLast(EcgMarker(unixNs, text))
    }

    fun writeSample(unixNs: Long, voltageUv: Int) {
        check(result == null)
        require(count < 7_000_000)
        if (count > 0) {
            require(unixNs > lastNs)
            require(Math.subtractExact(unixNs, firstNs) <= 14L * 3600_000_000_000L)
        }
        val marker = markers.firstOrNull()?.takeIf { it.unixNs <= unixNs }
        val markerText = marker?.text.orEmpty().replace('\r', ' ').replace('\n', ' ')
        val escaped = if (',' in markerText || '"' in markerText)
            "\"" + markerText.replace("\"", "\"\"") + "\"" else markerText
        val rrText = rr.firstOrNull()?.let { "%.2f".format(Locale.US, it) }.orEmpty()
        val hrText = hr.firstOrNull()?.toString().orEmpty()
        val row = "%d,%.4f,%s,%s,%s\n".format(Locale.US, unixNs, voltageUv / 1000.0, hrText, rrText, escaped)
            .toByteArray(Charsets.UTF_8)
        require(headerBytes.size.toLong() + row.size <= maxPartBytes) { "ECG row exceeds part capacity" }
        if (output == null || offset + row.size > maxPartBytes) {
            if (output != null) {
                closePart()
                if (unixNs - lastNs > CONTINUITY_NS) { group++; part = 0 }
            }
            openPart()
            lastSyncNs = unixNs
        }
        output!!.write(row)
        offset += row.size
        hr.removeFirstOrNull()
        rr.removeFirstOrNull()
        if (marker != null) markers.removeFirst()
        if (count == 0L) firstNs = unixNs
        count++
        lastNs = unixNs
        if (marker != null || unixNs - lastSyncNs >= CONTINUITY_NS) flushAndSync()
    }

    private fun openPart() {
        val groupPrefix = if (group == 1) prefix else "${prefix}_g$group"
        file = File(directory, "$groupPrefix-${part + 1}.csv")
        Files.createFile(file.toPath())
        stream = FileOutputStream(file)
        output = stream.buffered()
        output!!.write(headerBytes)
        offset = headerBytes.size.toLong()
        part++
    }

    fun flushAndSync() {
        output?.let {
            it.flush()
            stream.fd.sync()
            lastSyncNs = lastNs
        }
    }

    fun currentPartByteOffset(): Long = offset

    private fun closePart() {
        val current = output ?: return
        try { flushAndSync() } finally { current.close() }
        output = null
        parts += EcgPart(file, offset, sha256Hex(file))
    }

    fun close(): EcgRecordingResult {
        result?.let { return it }
        closePart()
        return EcgRecordingResult(parts.toList(), count, lastNs - firstNs,
            rr.toList(), markers.toList(), hr.toList()).also { result = it }
    }
}
