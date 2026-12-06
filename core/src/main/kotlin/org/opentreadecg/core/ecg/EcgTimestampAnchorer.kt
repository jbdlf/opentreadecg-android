package org.opentreadecg.core.ecg

class EcgTimestampAnchorer {
    var anchorSensorNs: Long? = null
        private set
    var anchorUtcNs = 0L
        private set
    var anchorMonotonicNs = 0L
        private set
    var lastGapNs = 0L
        private set
    var clockResetCount = 0
        private set
    private var lastUnixNs: Long? = null
    private var lastSensorNs: Long? = null

    fun anchorBatch(sensorNs: LongArray, wallClockUtcNs: Long, monotonicNs: Long): LongArray {
        if (sensorNs.isEmpty()) return longArrayOf()
        require(sensorNs.first() >= 0)
        for (i in 1 until sensorNs.size) require(sensorNs[i] >= sensorNs[i - 1])
        val end = sensorNs.last()
        val anchor = anchorSensorNs
        if (anchor == null) {
            anchorSensorNs = end
            anchorUtcNs = wallClockUtcNs
            anchorMonotonicNs = monotonicNs
        } else {
            val elapsed = monotonicNs - anchorMonotonicNs
            val drift = (end - anchor) - elapsed
            if (end < lastSensorNs!! || drift !in -2_000_000_000L..2_000_000_000L) {
                clockResetCount++
                anchorUtcNs += elapsed
                anchorMonotonicNs = monotonicNs
                anchorSensorNs = end
            }
        }
        lastSensorNs = end
        val previousEnd = lastUnixNs
        val mapped = LongArray(sensorNs.size) { i ->
            val candidate = anchorUtcNs + (sensorNs[i] - anchorSensorNs!!)
            val stamp = lastUnixNs?.let { maxOf(candidate, it + 1) } ?: candidate
            lastUnixNs = stamp
            stamp
        }
        lastGapNs = previousEnd?.let { mapped.first() - it } ?: 0
        return mapped
    }
}
