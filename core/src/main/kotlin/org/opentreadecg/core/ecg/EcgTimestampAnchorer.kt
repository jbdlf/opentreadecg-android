package org.opentreadecg.core.ecg

private const val NOMINAL_SAMPLE_PERIOD_NS = 7_692_308L // 1 s / 130 Hz
private const val CONTINUOUS_SENSOR_GAP_MAX_NS = 250_000_000L // 250 ms continuous crystal threshold
private const val DISCONTINUITY_DRIFT_TOLERANCE_NS = 2_000_000_000L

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
    private var lastBatchMonotonicNs = 0L

    fun anchorBatch(sensorNs: LongArray, wallClockUtcNs: Long, monotonicNs: Long): LongArray {
        if (sensorNs.isEmpty()) return longArrayOf()
        require(sensorNs.first() >= 0)
        for (i in 1 until sensorNs.size) require(sensorNs[i] >= sensorNs[i - 1])
        val first = sensorNs.first()
        val end = sensorNs.last()
        val prevSensor = lastSensorNs

        if (anchorSensorNs == null || prevSensor == null) {
            anchorSensorNs = end
            anchorUtcNs = wallClockUtcNs
            anchorMonotonicNs = monotonicNs
        } else {
            val sensorGap = first - prevSensor
            val isContinuous = sensorGap in 1L..CONTINUOUS_SENSOR_GAP_MAX_NS
            val sensorRollback = first <= prevSensor || end < prevSensor
            val sensorDelta = end - prevSensor
            val monotonicDelta = monotonicNs - lastBatchMonotonicNs
            val stepDrift = sensorDelta - monotonicDelta
            val hasDiscontinuity = !isContinuous && stepDrift !in -DISCONTINUITY_DRIFT_TOLERANCE_NS..DISCONTINUITY_DRIFT_TOLERANCE_NS

            if (sensorRollback || hasDiscontinuity) {
                clockResetCount++
                anchorUtcNs += (monotonicNs - anchorMonotonicNs)
                anchorMonotonicNs = monotonicNs
                anchorSensorNs = end
            }
        }

        lastSensorNs = end
        lastBatchMonotonicNs = monotonicNs

        val previousEnd = lastUnixNs
        val rawFirst = anchorUtcNs + (first - anchorSensorNs!!)
        val batchShift = if (previousEnd != null && rawFirst <= previousEnd) {
            (previousEnd + NOMINAL_SAMPLE_PERIOD_NS) - rawFirst
        } else {
            0L
        }

        val mapped = LongArray(sensorNs.size) { i ->
            val candidate = anchorUtcNs + (sensorNs[i] - anchorSensorNs!!) + batchShift
            val stamp = lastUnixNs?.let { maxOf(candidate, it + 1L) } ?: candidate
            lastUnixNs = stamp
            stamp
        }
        lastGapNs = previousEnd?.let { mapped.first() - it } ?: 0L
        return mapped
    }
}
