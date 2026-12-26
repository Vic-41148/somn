package dev.vic41148.somn.feature.tracking.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2: the spike ring buffer the audio filter matches against must stay fresh
 * (audio events close seconds after they start) and bounded (a shaking phone
 * emits significant-motion per sample).
 */
class MotionSpikeBufferTest {

    @Test
    fun `spikes within the max age are kept`() {
        val spikes = ArrayDeque(listOf(10_000L, 20_000L, 30_000L))

        pruneMotionSpikes(spikes, nowMs = 30_000L)

        assertEquals(listOf(10_000L, 20_000L, 30_000L), spikes.toList())
    }

    @Test
    fun `spikes older than the max age are pruned`() {
        val spikes = ArrayDeque(listOf(10_000L, 20_000L, 30_000L))

        pruneMotionSpikes(spikes, nowMs = 30_000L + MOTION_SPIKE_MAX_AGE_MS + 1)

        assertTrue("expected all pruned, got $spikes", spikes.isEmpty())
    }

    @Test
    fun `buffer is capped oldest-first`() {
        val spikes = ArrayDeque<Long>()
        val now = 1_000_000L
        repeat(MOTION_SPIKE_MAX_COUNT + 50) { index ->
            spikes.addLast(now - (MOTION_SPIKE_MAX_COUNT + 50 - index) * 100L)
        }

        pruneMotionSpikes(spikes, nowMs = now)

        assertEquals(MOTION_SPIKE_MAX_COUNT, spikes.size)
        // Newest 128 kept: offsets 128..1 hundred-ms steps remain, oldest dropped.
        assertEquals(now - MOTION_SPIKE_MAX_COUNT * 100L, spikes.first())
        assertEquals(now - 100L, spikes.last())
    }
}
