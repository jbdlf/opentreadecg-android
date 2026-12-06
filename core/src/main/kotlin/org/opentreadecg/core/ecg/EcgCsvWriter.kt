package org.opentreadecg.core.ecg

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import org.opentreadecg.core.export.sha256Hex

internal const val CSV_HEADER = "UNIX Timestamp,ECG,HR,RR,Marker\n"
internal const val MAX_PART_BYTES = 128_000_000L
internal const val CONTINUITY_NS = 10_000_000_000L
internal const val RR_STALE_NS = 15_000_000_000L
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

    private data class QueuedRr(val rrMs: Double, val arrivalUnixNs: Long?)

    private val rr = ArrayDeque<QueuedRr>()
    private val expiredRr = mutableListOf<Double>()
    private var pendingHr: Int? = null
    private val markers = ArrayDeque<EcgMarker>()
    private val parts = mutableListOf<EcgPart>()
    private var count = 0L
    private var firstNs = 0L
    private var lastNs = 0L
    private var lastSyncNs = 0L
    private var bufferedOffset = 0L
    private var syncedOffset = 0L
    private var group = 1
    private var part = 0
    private var activeFile: File? = null
    private var stream: FileOutputStream? = null
    private var output: BufferedOutputStream? = null
    private var result: EcgRecordingResult? = null
    var hasFailed = false
        private set

    fun currentPartFile(): File? = activeFile
    fun currentPartByteOffset(): Long = bufferedOffset
    fun lastSyncedByteOffset(): Long = syncedOffset

    fun onHeartRate(
        bpm: Int,
        rrs: List<Int> = emptyList(),
        rrsMs: List<Int> = emptyList(),
        arrivalUnixNs: Long? = null,
    ) {
        check(result == null && !hasFailed)
        if (bpm > 0) pendingHr = bpm
        if (rrs.isEmpty()) {
            rrsMs.filter { it > 0 }.forEach { rr.addLast(QueuedRr(it.toDouble(), arrivalUnixNs)) }
        } else {
            rrs.filter { it > 0 }.forEach { rr.addLast(QueuedRr(it * 1000.0 / 1024.0, arrivalUnixNs)) }
        }
    }

    fun addMarker(unixNs: Long, text: String) {
        check(result == null && !hasFailed)
        markers.addLast(EcgMarker(unixNs, text))
    }

    fun writeSample(unixNs: Long, voltageUv: Int) {
        check(result == null) { "ECG writer is closed" }
        check(!hasFailed) { "ECG writer failed after a previous I/O error" }
        require(count < 7_000_000)
        if (count > 0) {
            require(unixNs > lastNs)
            require(Math.subtractExact(unixNs, firstNs) <= 14L * 3600_000_000_000L)
        }
        while (true) {
            val head = rr.firstOrNull() ?: break
            val arrived = head.arrivalUnixNs
            if (arrived != null && unixNs - arrived > RR_STALE_NS) {
                expiredRr += rr.removeFirst().rrMs
            } else {
                break
            }
        }
        val marker = markers.firstOrNull()?.takeIf { it.unixNs <= unixNs }
        val markerText = marker?.text.orEmpty().replace('\r', ' ').replace('\n', ' ')
        val escaped = if (',' in markerText || '"' in markerText) {
            "\"" + markerText.replace("\"", "\"\"") + "\""
        } else {
            markerText
        }
        val rrText = rr.firstOrNull()?.let { "%.2f".format(Locale.US, it.rrMs) }.orEmpty()
        val hrText = pendingHr?.toString().orEmpty()
        val row = "%d,%.4f,%s,%s,%s\n".format(Locale.US, unixNs, voltageUv / 1000.0, hrText, rrText, escaped)
            .toByteArray(Charsets.UTF_8)
        require(headerBytes.size.toLong() + row.size <= maxPartBytes) { "ECG row exceeds part capacity" }

        try {
            if (output == null || bufferedOffset + row.size > maxPartBytes) {
                if (output != null) {
                    closePart()
                    if (unixNs - lastNs > CONTINUITY_NS) {
                        group++
                        part = 0
                    }
                }
                openPart()
                lastSyncNs = unixNs
            }
            output!!.write(row)
            bufferedOffset += row.size
            pendingHr = null
            rr.removeFirstOrNull()
            if (marker != null) markers.removeFirst()
            if (count == 0L) firstNs = unixNs
            count++
            lastNs = unixNs
            if (marker != null || unixNs - lastSyncNs >= CONTINUITY_NS) flushAndSync()
        } catch (e: IOException) {
            markFailed()
            throw e
        }
    }

    private fun openPart() {
        val groupPrefix = if (group == 1) prefix else "${prefix}_g$group"
        val nextFile = File(directory, "$groupPrefix-${part + 1}.csv")
        Files.createFile(nextFile.toPath())
        val fos = FileOutputStream(nextFile)
        val bos = fos.buffered()
        bos.write(headerBytes)
        activeFile = nextFile
        stream = fos
        output = bos
        bufferedOffset = headerBytes.size.toLong()
        syncedOffset = 0L
        part++
    }

    fun flushAndSync() {
        val bos = output ?: return
        val fos = stream ?: return
        try {
            bos.flush()
            fos.fd.sync()
            syncedOffset = bufferedOffset
            lastSyncNs = lastNs
        } catch (e: IOException) {
            markFailed()
            throw e
        }
    }

    private fun markFailed() {
        hasFailed = true
        runCatching { output?.close() }
        runCatching { stream?.close() }
        output = null
        stream = null
    }

    private fun closePart() {
        val currentOut = output ?: return
        val currentFile = activeFile ?: return
        try {
            flushAndSync()
        } finally {
            runCatching { currentOut.close() }
            runCatching { stream?.close() }
            output = null
            stream = null
        }
        parts += EcgPart(currentFile, bufferedOffset, sha256Hex(currentFile))
    }

    fun close(): EcgRecordingResult {
        result?.let { return it }
        if (!hasFailed) {
            runCatching { closePart() }.onFailure { markFailed() }
        }
        val remainingHr = listOfNotNull(pendingHr)
        val remainingRr = expiredRr + rr.map { it.rrMs }
        return EcgRecordingResult(
            parts = parts.toList(),
            sampleCount = count,
            durationNs = if (count > 0) lastNs - firstNs else 0L,
            trailingRrMs = remainingRr,
            trailingMarkers = markers.toList(),
            trailingHeartRatesBpm = remainingHr,
        ).also { result = it }
    }
}
