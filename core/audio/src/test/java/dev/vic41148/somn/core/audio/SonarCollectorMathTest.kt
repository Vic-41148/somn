package dev.vic41148.somn.core.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SonarCollectorMathTest {

    private fun sineWave(freqHz: Float, sampleRate: Int, length: Int, amp: Float = 0.5f): FloatArray =
        FloatArray(length) { i ->
            (amp * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
        }

    @Test
    fun `extractBandPeakNormalized is scale invariant across calibration and epoch buffer sizes`() {
        val sampleRate = 44_100
        val smallChunk = sineWave(19_000f, sampleRate, 4096, amp = 0.6f)
        val epochChunk = sineWave(19_000f, sampleRate, sampleRate, amp = 0.6f)

        val smallPeak = extractBandPeakNormalized(smallChunk, sampleRate = sampleRate)
        val epochPeak = extractBandPeakNormalized(epochChunk, sampleRate = sampleRate)

        assertTrue("smallChunk peak ($smallPeak) should detect 19kHz tone", smallPeak > 0.3f)
        assertTrue("epochChunk peak ($epochPeak) should detect 19kHz tone", epochPeak > 0.3f)
        assertTrue(
            "normalized peaks across 4096 and 44100 lengths must match closely ($smallPeak vs $epochPeak)",
            abs(smallPeak - epochPeak) < 0.2f
        )
    }

    @Test
    fun `extractBandPeakNormalized attenuates audible low frequency noise outside 18_5 to 19_5 kHz`() {
        val sampleRate = 44_100
        val inBand = sineWave(19_000f, sampleRate, sampleRate, amp = 0.5f)
        val speechNoise = sineWave(1_000f, sampleRate, sampleRate, amp = 0.5f)

        val bandAmp = extractBandPeakNormalized(inBand, sampleRate = sampleRate)
        val noiseAmp = extractBandPeakNormalized(speechNoise, sampleRate = sampleRate)

        assertTrue("1kHz energy ($noiseAmp) must stay negligible vs 19kHz ($bandAmp)", noiseAmp < bandAmp * 0.05f)
    }
}
