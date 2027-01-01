package dev.vic41148.somn.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class ShadowBreathingV2EstimatorTest {

    private fun synthBreathingPcm(
        seconds: Int,
        brpm: Double,
        sampleRate: Int = AudioCollector.SAMPLE_RATE
    ): ShortArray {
        val rng = Random(42)
        val n = seconds * sampleRate
        val fBreath = brpm / 60.0
        return ShortArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Amplitude-modulated broadband breath proxy spanning 200-3200 Hz.
            val env = 0.1 + 0.9 * (0.5 + 0.5 * sin(2.0 * PI * fBreath * t)).let { it * it }
            val carrier = sin(2.0 * PI * 300.0 * t) * 0.25 +
                sin(2.0 * PI * 600.0 * t) * 0.25 +
                sin(2.0 * PI * 1200.0 * t) * 0.25 +
                sin(2.0 * PI * 2200.0 * t) * 0.25 +
                (rng.nextDouble() - 0.5) * 0.1
            (env * carrier * 12000.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun `detects periodic 15 bpm multi-band breathing after 3 agreeing consecutive windows`() {
        val estimator = ShadowBreathingV2Estimator()
        val pcm = synthBreathingPcm(seconds = 150, brpm = 15.0)
        var lastEmitted: Double? = null
        val chunk = AudioCollector.SAMPLE_RATE
        for (offset in 0 until pcm.size step chunk) {
            val end = minOf(offset + chunk, pcm.size)
            val res = estimator.processBuffer(pcm.copyOfRange(offset, end))
            if (res?.brpm != null) lastEmitted = res.brpm
        }
        assertNotNull("Expected 15 bpm emission after 3 consecutive windows", lastEmitted)
        assertEquals(15.0, lastEmitted!!, 1.5)
        val summary = estimator.sessionSummary()
        assertTrue(summary.acceptedWindows >= 1)
        assertFalse(summary.hasReliableNightSummary) // < 20 windows
    }

    @Test
    fun `abstains on silence and heavily masked windows`() {
        val estimator = ShadowBreathingV2Estimator()
        val silence = ShortArray(AudioCollector.SAMPLE_RATE)
        repeat(150) {
            assertNull(estimator.processBuffer(silence)?.brpm)
        }
        estimator.reset()
        val pcm = synthBreathingPcm(seconds = 150, brpm = 14.0)
        val chunk = AudioCollector.SAMPLE_RATE
        for (offset in 0 until pcm.size step chunk) {
            val end = minOf(offset + chunk, pcm.size)
            assertNull(estimator.processBuffer(pcm.copyOfRange(offset, end), masked = true)?.brpm)
        }
        assertEquals(0, estimator.sessionSummary().acceptedWindows)
    }

    @Test
    fun `detects 15 bpm breathing despite periodic full-scale masked spikes`() {
        val estimator = ShadowBreathingV2Estimator()
        val pcm = synthBreathingPcm(seconds = 150, brpm = 15.0)
        val chunk = AudioCollector.SAMPLE_RATE
        var lastEmitted: Double? = null
        for (sec in 0 until 150) {
            val offset = sec * chunk
            val isSpike = sec > 0 && sec % 25 == 0
            val buf = if (isSpike) {
                ShortArray(chunk) { i -> if (i % 2 == 0) Short.MAX_VALUE else (-Short.MAX_VALUE).toShort() }
            } else {
                pcm.copyOfRange(offset, offset + chunk)
            }
            val res = estimator.processBuffer(buf, masked = isSpike)
            if (res?.brpm != null) lastEmitted = res.brpm
        }
        assertNotNull("Expected 15 bpm emission despite masked +40 dB spikes", lastEmitted)
        assertEquals(15.0, lastEmitted!!, 1.5)
    }

    private fun synthBimodalBreathingPcm(
        seconds: Int,
        brpm: Double,
        exhaleScale: Double,
        sampleRate: Int = AudioCollector.SAMPLE_RATE
    ): ShortArray {
        val rng = Random(123)
        val n = seconds * sampleRate
        val fBreath = brpm / 60.0
        return ShortArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val phase = sin(2.0 * PI * fBreath * t)
            val env = 1.0 + 0.5 * maxOf(0.0, phase) + 0.5 * exhaleScale * maxOf(0.0, -phase)
            val carrier = sin(2.0 * PI * 300.0 * t) * 0.25 +
                sin(2.0 * PI * 600.0 * t) * 0.25 +
                sin(2.0 * PI * 1200.0 * t) * 0.25 +
                sin(2.0 * PI * 2200.0 * t) * 0.25 +
                (rng.nextDouble() - 0.5) * 0.1
            (env * carrier * 8000.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun `detects asymmetric bimodal inhale-exhale breathing at 15 bpm`() {
        val estimator = ShadowBreathingV2Estimator()
        val pcm = synthBimodalBreathingPcm(seconds = 150, brpm = 15.0, exhaleScale = 0.7)
        var lastEmitted: Double? = null
        val chunk = AudioCollector.SAMPLE_RATE
        for (offset in 0 until pcm.size step chunk) {
            val end = minOf(offset + chunk, pcm.size)
            val res = estimator.processBuffer(pcm.copyOfRange(offset, end))
            if (res?.brpm != null) lastEmitted = res.brpm
        }
        assertNotNull("Expected 15 bpm emission for asymmetric bimodal envelope", lastEmitted)
        assertEquals(15.0, lastEmitted!!, 1.5)
        assertTrue(estimator.sessionSummary().acceptedWindows >= 1)
    }

    @Test
    fun `detects symmetric bimodal inhale-exhale breathing at 15 bpm via 2f0 fallback`() {
        val estimator = ShadowBreathingV2Estimator()
        // Equal inhale/exhale puts dominant envelope energy at 30 bpm > hiSearch (25.2 bpm).
        val pcm = synthBimodalBreathingPcm(seconds = 150, brpm = 15.0, exhaleScale = 1.0)
        var lastEmitted: Double? = null
        val chunk = AudioCollector.SAMPLE_RATE
        for (offset in 0 until pcm.size step chunk) {
            val end = minOf(offset + chunk, pcm.size)
            val res = estimator.processBuffer(pcm.copyOfRange(offset, end))
            if (res?.brpm != null) lastEmitted = res.brpm
        }
        assertNotNull("Expected 15 bpm emission for symmetric bimodal envelope", lastEmitted)
        assertEquals(15.0, lastEmitted!!, 1.5)
        assertTrue(estimator.sessionSummary().acceptedWindows >= 1)
    }
}
