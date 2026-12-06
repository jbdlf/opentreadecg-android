package org.opentreadecg.app.data

import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Technical events only. Callers must not pass physiological values or device identifiers. */
fun interface DiagnosticSink {
    fun log(event: String, fields: Map<String, Any?>)

    companion object {
        val None = DiagnosticSink { _, _ -> }
    }
}

fun DiagnosticSink.logError(event: String, error: Throwable) =
    log(event, mapOf("error" to error.javaClass.simpleName))

/** Optional private `.jsonl` log, off by default and confined to `filesDir/diagnostics/`. */
class DiagnosticLogger(
    filesDir: File,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val maxFileBytes: Long = 1_000_000,
    private val maxFiles: Int = 3,
) : DiagnosticSink {
    private val directory = File(filesDir, DIRECTORY)

    // One-at-a-time dispatcher: preserves order and lets files()/clear() wait for queued writes.
    private val writer = io.limitedParallelism(1)

    @Volatile
    var enabled: Boolean = false

    override fun log(event: String, fields: Map<String, Any?>) {
        if (!enabled) return
        val time = Instant.now().toString()
        scope.launch(writer) {
            val line = JsonObject(
                buildMap {
                    put("time", JsonPrimitive(time))
                    put("event", JsonPrimitive(event))
                    for ((key, value) in fields) put(key, JsonPrimitive(value?.toString()))
                },
            ).toString() + "\n"
            try {
                append(line.toByteArray())
            } catch (_: IOException) {
                // Diagnostics are best effort and must never disturb a recording.
            }
        }
    }

    private fun append(line: ByteArray) {
        directory.mkdirs()
        if (file(0).length() + line.size > maxFileBytes) {
            file(maxFiles - 1).delete()
            for (index in maxFiles - 2 downTo 0) file(index).renameTo(file(index + 1))
        }
        java.io.FileOutputStream(file(0), true).use { it.write(line) }
    }

    private fun file(index: Int) =
        File(directory, if (index == 0) "diagnostics.jsonl" else "diagnostics.$index.jsonl")

    /** Existing log files, newest first. */
    suspend fun files(): List<File> = withContext(writer) {
        (0 until maxFiles).map(::file).filter { it.isFile && it.length() > 0 }
    }

    suspend fun clear() = withContext(writer) {
        directory.listFiles().orEmpty().forEach { it.delete() }
    }

    companion object {
        const val DIRECTORY = "diagnostics"
    }
}
