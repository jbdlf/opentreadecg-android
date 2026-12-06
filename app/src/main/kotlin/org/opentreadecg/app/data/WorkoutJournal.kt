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
 * [syncIntervalMs]. Events that could not be written stay queued in order for the next attempt, so a
 * temporary I/O error never leaves a torn line or a gap in the middle of the file.
 */
class WorkoutJournalWriter(file: File, private val syncIntervalMs: Long = 10_000L) : Closeable {
    private val output = RandomAccessFile(file, "rw").apply { seek(length()) }
    private val pending = ArrayDeque<ByteArray>()
    private var goodOffset = output.length()
    private var lastSyncMs: Long? = null

    @Throws(IOException::class)
    fun append(event: WorkoutJournalEvent) {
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
