package org.opentreadecg.app.ble

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentreadecg.app.ble.polar.EcgRingBuffer
import org.opentreadecg.app.ble.polar.EcgSnapshot

class EcgRingBufferTest {
    @Test
    fun partiallyFilledBufferReturnsOnlyWrittenSamples() {
        val buffer = EcgRingBuffer(5)
        buffer.appendMicrovolts(intArrayOf(1000, 2000))
        val dest = FloatArray(5) { -1f }
        val (count, writeSeq) = buffer.copyLatestInto(dest)
        assertEquals(2, count)
        assertEquals(2L, writeSeq)
        assertArrayEquals(floatArrayOf(1f, 2f, -1f, -1f, -1f), dest, 0f)
    }

    @Test
    fun wrapAroundKeepsOldestFirstOrder() {
        val buffer = EcgRingBuffer(5)
        for (i in 1..13) buffer.appendMv(i.toFloat())
        val full = FloatArray(5)
        assertEquals(5, buffer.copyLatestInto(full).count)
        assertArrayEquals(floatArrayOf(9f, 10f, 11f, 12f, 13f), full, 0f)

        val window = FloatArray(3)
        assertEquals(3, buffer.copyLatestInto(window).count)
        assertArrayEquals(floatArrayOf(11f, 12f, 13f), window, 0f)
    }

    @Test
    fun clearEmptiesTheBufferAndAdvancesTheSequence() {
        val buffer = EcgRingBuffer(4)
        buffer.appendMv(1f)
        val before = buffer.copyLatestInto(FloatArray(4)).writeSeq
        buffer.clear()
        val after = buffer.copyLatestInto(FloatArray(4))
        assertEquals(0, after.count)
        assertTrue(after.writeSeq > before)
    }

    @Test
    fun snapshotPacksLargeSequences() {
        val snapshot = EcgSnapshot(780, 1L shl 42)
        assertEquals(780, snapshot.count)
        assertEquals(1L shl 42, snapshot.writeSeq)
    }

    @Test
    fun concurrentReaderAlwaysSeesAContiguousWindow() {
        val buffer = EcgRingBuffer(780)
        val done = AtomicBoolean(false)
        // Sample values equal their sequence number and stay exactly representable as Float.
        val writer = thread {
            for (i in 1..2_000_000) buffer.appendMv(i.toFloat())
            done.set(true)
        }
        val dest = FloatArray(780)
        var reads = 0
        while (!done.get() || reads == 0) {
            val snapshot = buffer.copyLatestInto(dest)
            for (i in 0 until snapshot.count) {
                val expected = (snapshot.writeSeq - snapshot.count + 1 + i).toFloat()
                if (dest[i] != expected) throw AssertionError("Torn snapshot at $i: ${dest[i]} != $expected")
            }
            reads++
        }
        writer.join()
    }

    @Test
    fun nonFiniteSamplesAreIgnored() {
        val buffer = EcgRingBuffer(8)
        buffer.appendMv(0.25f)
        buffer.appendMv(Float.NaN)
        buffer.appendMv(Float.POSITIVE_INFINITY)
        buffer.appendMv(Float.NEGATIVE_INFINITY)
        buffer.appendMv(-0.5f)
        val dest = FloatArray(8)
        val snap = buffer.copyLatestInto(dest)
        assertEquals(2, snap.count)
        assertEquals(0.25f, dest[0], 0f)
        assertEquals(-0.5f, dest[1], 0f)
    }

    @Test
    fun copyLatestIntoDoesNotAllocate() {
        val buffer = EcgRingBuffer()
        repeat(1000) { buffer.appendMv(it.toFloat()) }
        val dest = FloatArray(780)
        var sink = 0L
        repeat(20_000) { sink += buffer.copyLatestInto(dest).writeSeq } // warm up
        val before = allocatedBytes()
        repeat(100_000) { sink += buffer.copyLatestInto(dest).writeSeq }
        val perCall = (allocatedBytes() - before) / 100_000.0
        assertTrue(sink > 0)
        assertTrue("Allocated $perCall bytes per call", perCall < 1.0)
    }

    // Reflection because java.lang.management is absent from the Android compile classpath.
    private fun allocatedBytes(): Long {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        return Class.forName("com.sun.management.ThreadMXBean")
            .getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
            .invoke(bean, Thread.currentThread().id) as Long
    }
}
