package dev.vic41148.somn.core.audio

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class BreathingRateEstimatorTest {

    /**
     * 60 one-second buffers whose amplitude envelope breathes at 6/min (one peak every
     * 10s). A correct estimator returns a non-null rate below 8 - the service's
     * low-breath alert threshold. The old 8..40 return range mapped this to null,
     * leaving the alert unreachable.
     */
    @Test
    fun `slow breathing below 8 per minute still returns an estimate`() {
        val estimator = BreathingRateEstimator()
        val sampleRate = AudioCollector.SAMPLE_RATE
        var estimate: Int? = null
        for (second in 0 until 60) {
            // Envelope phase is continuous across buffers (10s period = 6 breaths/min).
            val buffer = ShortArray(sampleRate) { i ->
                val t = second + i.toDouble() / sampleRate
                val envelope = 6000.0 + 4500.0 * sin(2 * PI * t / 10.0)
                (envelope * sin(2 * PI * 220.0 * t)).toInt().toShort()
            }
            estimate = estimator.estimateBrpm(buffer)
        }
        assertNotNull("6 breaths/min envelope must yield an estimate, not null", estimate)
        assertTrue("expected a low estimate (<8), was $estimate", estimate!! < 8)
    }

    @Test
    fun `constant low ambient tone or white noise returns null instead of bogus 38 BRPM`() {
        val estimator = BreathingRateEstimator()
        val sampleRate = AudioCollector.SAMPLE_RATE
        val rng = Random(42)
        for (second in 0 until 60) {
            val buffer = ShortArray(sampleRate) {
                (rng.nextInt(-30, 31)).toShort()
            }
            val estimate = estimator.estimateBrpm(buffer)
            assertNull("stationary room noise must not produce BRPM, got $estimate at ${second}s", estimate)
        }
    }

    @Test
    fun `constant amplitude square-rms tone above noise floor returns null`() {
        val estimator = BreathingRateEstimator()
        val sampleRate = AudioCollector.SAMPLE_RATE
        for (second in 0 until 60) {
            val buffer = ShortArray(sampleRate) { 20 }
            assertNull(estimator.estimateBrpm(buffer))
        }
    }

    @Test
    fun `normal 15 BRPM breathing still detects accurately and reset clears prior history`() {
        val estimator = BreathingRateEstimator()
        val sampleRate = AudioCollector.SAMPLE_RATE
        var estimate: Int? = null
        for (second in 0 until 60) {
            val buffer = ShortArray(sampleRate) { i ->
                val t = second + i.toDouble() / sampleRate
                // 15 breaths/min = 4.0s period
                val envelope = 4000.0 + 2500.0 * sin(2 * PI * t / 4.0)
                (envelope * sin(2 * PI * 220.0 * t)).toInt().toShort()
            }
            estimate = estimator.estimateBrpm(buffer)
        }
        assertNotNull(estimate)
        assertTrue("expected ~15 BRPM, was $estimate", estimate!! in 13..17)

        estimator.reset()
        val singleSilenceBuffer = ShortArray(sampleRate)
        assertNull("after reset, <30s of history must return null", estimator.estimateBrpm(singleSilenceBuffer))
    }
}
