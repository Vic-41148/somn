package dev.vic41148.somn.core.audio.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2 (#204): a DND notification buzz shows up in the accelerometer magnitude as
 * sustained small jitter - many samples above resting noise but below the
 * 1.5 m/s^2 significant-motion threshold - where a mattress bump is a single
 * gross spike and a still phone is quiet. The detector must tell them apart.
 */
class VibrationBurstDetectorTest {

    @Test
    fun sustainedSmallJitterIsABurstStartingAtTheFirstJitterSample() {
        val detector = VibrationBurstDetector()
        var emitted: Long? = null
        for (index in 0 until 8) {
            val result = detector.onSample(0.4f, 10_000L + index * 100L)
            if (emitted == null) emitted = result
        }

        assertNotNull(emitted)
        assertEquals(10_000L, emitted)
    }

    @Test
    fun longBuzzReemitsAfterCooldownSoTheWholeBuzzIsCovered() {
        val detector = VibrationBurstDetector()
        val emits = mutableListOf<Long>()
        for (index in 0 until 30) {
            detector.onSample(0.4f, 10_000L + index * 100L)?.let { emits += it }
        }

        assertTrue("expected at least two emits, got $emits", emits.size >= 2)
        assertTrue(
            "re-emit must respect the cooldown, got $emits",
            emits.zipWithNext().all { (first, second) -> second - first >= 1_000L }
        )
    }

    @Test
    fun singleGrossSpikeIsNotAVibrationBurst() {
        val detector = VibrationBurstDetector()

        val result = detector.onSample(2.5f, 10_000L)

        assertNull(result)
    }

    @Test
    fun quietSamplesNeverEmit() {
        val detector = VibrationBurstDetector()
        var emitted: Long? = null
        for (index in 0 until 20) {
            val result = detector.onSample(0.02f, 10_000L + index * 100L)
            if (result != null) emitted = result
        }

        assertNull(emitted)
    }

    @Test
    fun twoJitterSamplesAreTooShortToCallABurst() {
        val detector = VibrationBurstDetector()

        assertNull(detector.onSample(0.4f, 10_000L))
        assertNull(detector.onSample(0.4f, 10_100L))
        // Run dies here; a later isolated pair must restart from zero.
        assertNull(detector.onSample(0.02f, 10_200L))
        assertNull(detector.onSample(0.4f, 20_000L))
        assertNull(detector.onSample(0.4f, 20_100L))
    }

    @Test
    fun jitterInterruptedByGrossMotionRestartsTheRun() {
        val detector = VibrationBurstDetector()
        detector.onSample(0.4f, 10_000L)
        detector.onSample(0.4f, 10_100L)
        detector.onSample(0.4f, 10_200L)
        // Gross bump breaks the jitter run (it is its own spike via lift events).
        detector.onSample(2.0f, 10_300L)

        assertNull(detector.onSample(0.4f, 10_400L))
        assertNull(detector.onSample(0.4f, 10_500L))
    }
}
