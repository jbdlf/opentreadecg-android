package org.opentreadecg.app.ui.components

/**
 * Decides how much of the ECG is visible at each frame. The sensor delivers about half a second of
 * signal at a time, so showing samples on arrival would make the trace jump. The playhead instead moves
 * at the sampling rate, waits when it runs out of samples and skips ahead when it falls too far behind.
 */
internal class EcgPlayhead(private val maxBacklog: Int, private val sampleRateHz: Double = 130.0) {
    private var exact = -1.0
    private var lastFrameNs = 0L

    /** Samples shown so far, on the same scale as `EcgSnapshot.writeSeq`. */
    var position = 0L
        private set

    /** Returns true if [position] changed. */
    fun advance(frameNs: Long, writeSeq: Long): Boolean {
        val elapsedNs = frameNs - lastFrameNs
        lastFrameNs = frameNs
        val end = writeSeq.toDouble()
        exact = if (exact < 0) end else exact + elapsedNs * sampleRateHz / 1e9
        if (exact > end) exact = end
        if (exact < end - maxBacklog) exact = end - maxBacklog
        val next = exact.toLong()
        val changed = next != position
        position = next
        return changed
    }
}
