package org.opentreadecg.app.data

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.serialization.json.Json
import org.opentreadecg.core.workout.WorkoutJournalEvent
import org.opentreadecg.core.workout.WorkoutResult
import org.opentreadecg.core.workout.replayWorkout

private val journalJson = Json { ignoreUnknownKeys = true }

/**
 * Append-only event log. Transitions are synced immediately and streaming events every
 * [syncIntervalMs]. The parent directory is synced on creation so the journal's directory entry
 * survives sudden power loss. Pending retries are bounded so a permanently full disk degrades
 * cleanly instead of growing memory without limit.
 */
class WorkoutJournalWriter(
    file: File,
    private val syncIntervalMs: Long = 10_000L,
    private val maxPendingEvents: Int = DEFAULT_MAX_PENDING,
) : Closeable {
    private val output: RandomAccessFile
    private val pending = ArrayDeque<ByteArray>()
    private var goodOffset: Long
    private var lastSyncMs: Long? = null
    var hasFailed = false
        private set

    init {
        val existed = file.exists()
        output = RandomAccessFile(file, "rw").apply { seek(length()) }
        goodOffset = output.length()
        if (!existed) {
            file.parentFile?.let(DurableFiles::syncDirectory)
        }
    }

    @Throws(IOException::class)
    fun append(event: WorkoutJournalEvent) {
        if (hasFailed) throw IOException("Journal writer failed after sustained storage error")
        if (pending.size >= maxPendingEvents) {
            hasFailed = true
            pending.clear()
            throw IOException("Journal pending queue limit ($maxPendingEvents) exceeded")
        }
        val line = journalJson.encodeToString(WorkoutJournalEvent.serializer(), event) + "\n"
        pending.addLast(line.toByteArray())
        writePending()
        val syncDue = lastSyncMs?.let { event.nowEpochMs - it >= syncIntervalMs } ?: true
        if (event.isTransition || syncDue) {
            output.fd.sync()
            lastSyncMs = event.nowEpochMs
        }
    }

    private fun writePending() {
        if (output.length() != goodOffset) output.setLength(goodOffset)
        output.seek(goodOffset)
        while (pending.isNotEmpty()) {
            output.write(pending.first())
            goodOffset += pending.removeFirst().size
        }
    }

    override fun close() = output.close()

    private val WorkoutJournalEvent.isTransition: Boolean
        get() = when (this) {
            is WorkoutJournalEvent.Start, is WorkoutJournalEvent.Pause, is WorkoutJournalEvent.Resume,
            is WorkoutJournalEvent.ManualLap, is WorkoutJournalEvent.Marker, is WorkoutJournalEvent.Finish,
            -> true
            is WorkoutJournalEvent.Ftms, is WorkoutJournalEvent.Disconnected,
            is WorkoutJournalEvent.PolarHr, is WorkoutJournalEvent.Tick,
            -> false
        }

    companion object {
        const val DEFAULT_MAX_PENDING = 128
    }
}

/** Replays every intact event before the first torn line, or returns null without a usable start event. */
internal fun replayJournal(file: File): WorkoutResult? {
    if (!file.isFile) return null
    return file.useLines { lines ->
        val events = lines.map { line ->
            runCatching { journalJson.decodeFromString(WorkoutJournalEvent.serializer(), line) }.getOrNull()
        }.takeWhile { it != null }.filterNotNull()
        runCatching { replayWorkout(events) }.getOrNull()
    }
}
