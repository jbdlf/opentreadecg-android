package org.opentreadecg.core.workout

/**
 * Anchors a session's wall-clock UTC timeline to a monotonic clock so NTP or manual
 * clock adjustments cannot move workout timers backwards or hold back markers.
 */
class SessionClock(
    val startUtcMs: Long,
    val startMonotonicMs: Long,
) {
    fun nowEpochMs(monotonicMs: Long): Long =
        startUtcMs + (monotonicMs - startMonotonicMs).coerceAtLeast(0L)

    fun nowEpochNs(monotonicNs: Long): Long =
        startUtcMs * 1_000_000L + (monotonicNs - startMonotonicMs * 1_000_000L).coerceAtLeast(0L)
}
