package dev.vic41148.somn.feature.settings.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3: the Settings sensor test used to show only a 30-sample (~3s) mean, which
 * looks ~10x more sensitive than overnight tracking's 300-sample (30s) epoch
 * mean (#210). [RollingMovementWindow] mirrors the real epoch averaging so the
 * 3s burst and its 30s tracking-epoch equivalent can be compared directly.
 */
class SmartWakeRollingWindowTest {

    @Test
    fun `empty window reports zero mean and deviation`() {
        val window = RollingMovementWindow(TRACKING_EPOCH_SAMPLES)

        assertEquals(0, window.size)
        assertFalse(window.isFull)
        assertEquals(0f, window.fillFraction, 0f)
        assertEquals(0f, window.mean(), 0f)
        assertEquals(0f, window.populationStdDev(), 0f)
    }

    @Test
    fun `partial window averages only the samples seen so far`() {
        val window = RollingMovementWindow(TRACKING_EPOCH_SAMPLES)
        repeat(30) { window.add(0.2f) }

        assertEquals(30, window.size)
        assertFalse(window.isFull)
        assertEquals(0.1f, window.fillFraction, 1e-6f)
        assertEquals(0.2f, window.mean(), 1e-6f)
        assertEquals(0f, window.populationStdDev(), 1e-6f)
    }

    @Test
    fun `full tracking window drops the oldest samples`() {
        val window = RollingMovementWindow(5)
        listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f).forEach(window::add)

        assertTrue(window.isFull)
        assertEquals(1f, window.fillFraction, 0f)
        // Window holds 3..7: mean 5, population SD sqrt(2).
        assertEquals(5f, window.mean(), 1e-6f)
        assertEquals(1.41421f, window.populationStdDev(), 1e-4f)
    }

    @Test
    fun `reset clears the window for the next test run`() {
        val window = RollingMovementWindow(TRACKING_EPOCH_SAMPLES)
        repeat(TRACKING_EPOCH_SAMPLES) { window.add(0.1f) }
        assertTrue(window.isFull)

        window.reset()

        assertEquals(0, window.size)
        assertFalse(window.isFull)
        assertEquals(0f, window.mean(), 0f)
    }

    @Test
    fun `three second burst dilutes tenfold in the thirty second tracking window`() {
        // Headline #210 mismatch: 3s of strong vibration on a still bed.
        val liveBurst = RollingMovementWindow(30)
        val trackingEpoch = RollingMovementWindow(TRACKING_EPOCH_SAMPLES)
        repeat(270) {
            trackingEpoch.add(0.01f)
        }
        repeat(30) {
            liveBurst.add(0.5f)
            trackingEpoch.add(0.5f)
        }

        assertEquals(0.5f, liveBurst.mean(), 1e-6f)
        // (270 * 0.01 + 30 * 0.5) / 300 = 0.059: the same burst that saturates
        // the instant line is a minor blip in the tracking epoch mean.
        assertEquals(0.059f, trackingEpoch.mean(), 1e-4f)
        assertTrue(trackingEpoch.isFull)
        assertTrue(trackingEpoch.mean() < liveBurst.mean() / 5f)
    }

    @Test
    fun `sustained movement fills the tracking window at full strength`() {
        val trackingEpoch = RollingMovementWindow(TRACKING_EPOCH_SAMPLES)
        repeat(TRACKING_EPOCH_SAMPLES) { trackingEpoch.add(0.2f) }

        assertTrue(trackingEpoch.isFull)
        assertEquals(0.2f, trackingEpoch.mean(), 1e-6f)
    }
}
