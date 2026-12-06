package org.opentreadecg.app.ble.polar

private const val COUNT_BITS = 20
private const val COUNT_MASK = (1L shl COUNT_BITS) - 1

/** Packed into one `Long` so reading the buffer once per frame allocates nothing. */
@JvmInline
value class EcgSnapshot private constructor(private val packed: Long) {
    constructor(count: Int, writeSeq: Long) : this((writeSeq shl COUNT_BITS) or count.toLong())

    /** Valid samples at the start of the destination array, oldest first. */
    val count: Int get() = (packed and COUNT_MASK).toInt()

    /** Total samples appended so far; unchanged means there is nothing new to draw. */
    val writeSeq: Long get() = packed ushr COUNT_BITS

    operator fun component1(): Int = count
    operator fun component2(): Long = writeSeq
}

/** Most recent ECG samples in mV for display. The default holds 6 s at 130 Hz. */
class EcgRingBuffer(val capacity: Int = 780) {
    init {
        require(capacity in 1..COUNT_MASK.toInt())
    }

    private val lock = Any()
    private val samples = FloatArray(capacity)
    private var next = 0
    private var size = 0
    private var writeSeq = 0L

    fun appendMv(mv: Float) {
        if (!mv.isFinite()) return
        synchronized(lock) { appendLocked(mv) }
    }

    /** Appends a whole BLE batch under a single lock acquisition. */
    fun appendMicrovolts(microvolts: IntArray) = synchronized(lock) {
        for (uv in microvolts) appendLocked(uv / 1000f)
    }

    private fun appendLocked(mv: Float) {
        samples[next] = mv
        next = if (next + 1 == capacity) 0 else next + 1
        if (size < capacity) size++
        writeSeq++
    }

    /** Copies the newest `min(size, dest.size)` samples into [dest], oldest first. */
    fun copyLatestInto(dest: FloatArray): EcgSnapshot = synchronized(lock) {
        val count = minOf(size, dest.size)
        var start = next - count
        if (start < 0) start += capacity
        val head = minOf(count, capacity - start)
        System.arraycopy(samples, start, dest, 0, head)
        System.arraycopy(samples, 0, dest, head, count - head)
        EcgSnapshot(count, writeSeq)
    }

    /** Drops the visible samples but keeps [EcgSnapshot.writeSeq] increasing so readers notice. */
    fun clear() = synchronized(lock) {
        next = 0
        size = 0
        writeSeq++
        Unit
    }
}
