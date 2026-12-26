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

    private fun runSyntheticBreathing(
        periodSeconds: Double,
        noiseAmp: Double = 0.0,
        seconds: Int = 60,
        seed: Int = 7
    ): BreathingEstimate? {
        val estimator = BreathingRateEstimator()
        val sampleRate = AudioCollector.SAMPLE_RATE
        val rng = Random(seed)
        var last: BreathingEstimate? = null
        for (second in 0 until seconds) {
            val buffer = ShortArray(sampleRate) { i ->
                val t = second + i.toDouble() / sampleRate
                val envelope = 4500.0 + 3000.0 * sin(2 * PI * t / periodSeconds)
                val noise = if (noiseAmp > 0.0) (rng.nextDouble() - 0.5) * 2.0 * noiseAmp else 0.0
                (envelope * sin(2 * PI * 220.0 * t) + noise).toInt().toShort()
            }
            last = estimator.estimateDetailed(buffer)
        }
        return last
    }

    @Test
    fun `autocorrelation detects 12 16 and 20 BRPM with noise without octave lock`() {
        val r12 = runSyntheticBreathing(periodSeconds = 5.0, noiseAmp = 300.0)
        val r16 = runSyntheticBreathing(periodSeconds = 3.75, noiseAmp = 300.0)
        val r20 = runSyntheticBreathing(periodSeconds = 3.0, noiseAmp = 300.0)

        assertNotNull(r12)
        assertNotNull(r16)
        assertNotNull(r20)
        assertTrue("expected ~12 BRPM (not harmonic 6), got ${r12!!.brpm}", r12.brpm in 11..13)
        assertTrue("expected ~16 BRPM (not harmonic 8), got ${r16!!.brpm}", r16.brpm in 15..17)
        assertTrue("expected ~20 BRPM (not harmonic 10), got ${r20!!.brpm}", r20.brpm in 19..21)
        assertTrue(r12.confidence >= BreathingRateEstimator.MIN_CONFIDENCE)
        assertTrue(r16.confidence >= BreathingRateEstimator.MIN_CONFIDENCE)
        assertTrue(r20.confidence >= BreathingRateEstimator.MIN_CONFIDENCE)
    }

    @Test
    fun `regular breathing yields low interval CV while irregular breathing yields higher CV`() {
        val regular = runSyntheticBreathing(periodSeconds = 4.0)
        assertNotNull(regular?.intervalCv)
        assertTrue("expected regular CV < 0.15, got ${regular!!.intervalCv}", regular.intervalCv!! < 0.15f)

        // Variable breath durations: 2.5s, 5.5s, 2.8s, 6.0s, ...
        val estimator = BreathingRateEstimator()
        val sampleRate = AudioCollector.SAMPLE_RATE
        val breathLengths = doubleArrayOf(2.5, 5.5, 2.8, 6.0, 2.6, 5.8, 3.0, 5.6, 2.5, 6.0)
        val phaseAt = DoubleArray(60 * sampleRate)
        var tCursor = 0.0
        var bIdx = 0
        while (tCursor < 60.0 && bIdx < breathLengths.size * 3) {
            val len = breathLengths[bIdx % breathLengths.size]
            val start = (tCursor * sampleRate).toInt()
            val end = ((tCursor + len) * sampleRate).toInt().coerceAtMost(phaseAt.size)
            for (s in start until end) {
                val frac = (s - start).toDouble() / (end - start)
                phaseAt[s] = sin(2 * PI * frac)
            }
            tCursor += len
            bIdx++
        }
        var irregular: BreathingEstimate? = null
        for (second in 0 until 60) {
            val base = second * sampleRate
            val buf = ShortArray(sampleRate) { i ->
                val env = 4500.0 + 3500.0 * phaseAt[base + i]
                (env * sin(2 * PI * 220.0 * (base + i) / sampleRate)).toInt().toShort()
            }
            estimator.estimateDetailed(buf)?.let { irregular = it }
        }
        val regularCv = regular.intervalCv!!
        val irregularCv = irregular?.intervalCv
        assertNotNull("irregular breathing must compute intervalCv", irregularCv)
        assertTrue(
            "expected irregular CV > 0.15 (and well above regular $regularCv), got $irregularCv",
            irregularCv!! > 0.15f && irregularCv > regularCv * 3f
        )
    }
}
