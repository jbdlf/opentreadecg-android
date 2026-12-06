package org.opentreadecg.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentreadecg.app.ui.components.EcgPlayhead
import org.opentreadecg.app.ui.components.highPassFilterInto

class EcgPlayheadTest {
    private val frameNs = 16_666_667L

    @Test
    fun `batched samples are revealed at a steady rate`() {
        val playhead = EcgPlayhead(maxBacklog = 130)
        var written = 73L
        playhead.advance(1, written)
        var largestStep = 0L
        for (frame in 1..1200) {
            // One 73-sample notification every 73/130 s, as the sensor sends them.
            written = 73L * (1 + (frame * frameNs * 130 / 1_000_000_000L) / 73)
            val before = playhead.position
            playhead.advance(1 + frame * frameNs, written)
            largestStep = maxOf(largestStep, playhead.position - before)
            assertTrue(playhead.position <= written)
        }
        assertTrue("jumped $largestStep samples", largestStep <= 3)
        assertTrue(written - playhead.position <= 80)
    }

    @Test
    fun `waits without new samples and never falls too far behind`() {
        val playhead = EcgPlayhead(maxBacklog = 130)
        playhead.advance(1, 500)
        assertEquals(500, playhead.position)
        assertFalse(playhead.advance(1 + 60 * frameNs, 500))
        assertTrue(playhead.advance(1 + 61 * frameNs, 2_000))
        assertEquals(1_870, playhead.position)
    }

    @Test
    fun `display high-pass filter removes DC offset while preserving sharp QRS pulse`() {
        val raw = FloatArray(520) { 1.4f } // +1.4 mV dry-strap DC offset
        raw[400] = 2.4f // +1.0 mV sharp R-peak pulse above baseline
        val filtered = FloatArray(520)
        highPassFilterInto(raw, filtered, raw.size)
        assertTrue("DC baseline should settle near 0, got ${filtered[399]}", kotlin.math.abs(filtered[399]) < 0.05f)
        assertTrue("QRS pulse should preserve amplitude, got ${filtered[400]}", filtered[400] > 0.85f)
    }
}
