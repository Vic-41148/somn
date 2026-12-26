package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.EPOCH_DURATION_MS
import org.junit.Assert.assertEquals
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

    @Test
    fun `computeSonarCalibrationStats captures mean stdDev p10 and p90`() {
        val samples = (1..11).map { it.toFloat() }
        val stats = computeSonarCalibrationStats(samples)

        assertEquals(6f, stats.mean, 0.001f)
        assertEquals(2f, stats.p10, 0.001f)
        assertEquals(10f, stats.p90, 0.001f)
        assertTrue(stats.stdDev > 3.0f)
        assertEquals(11, stats.sampleCount)
    }

    @Test
    fun `sonar normalization candidates handle zero variance safely via epsilon`() {
        val flatStats = computeSonarCalibrationStats(List(20) { 0.4f })
        val z = computeSonarZScore(0.45f, flatStats, eps = 0.005f)
        val ratio = computeSonarRatio(0.45f, flatStats.mean, eps = 0.005f)
        val nightNorm = computeSonarNightQuantile(listOf(0.4f, 0.4f, 0.45f, 0.5f), eps = 0.005f)

        assertTrue(z.isFinite() && z > 5f)
        assertTrue(ratio.isFinite() && abs(ratio - 0.125f) < 0.01f)
        assertEquals(4, nightNorm.size)
        assertTrue(nightNorm.all { it.isFinite() })
    }

    @Test
    fun `simulated sonar night routed through adaptive sonar classifier avoids 99 percent deep`() {
        val stats = computeSonarCalibrationStats(List(60) { i -> 0.50f + (i % 5 - 2) * 0.01f })
        val baseMs = 1_700_000_000_000L
        val epochs = (0 until 240).map { i ->
            val (peak, rawStd) = when {
                i in 0..9 -> 0.58f to 0.03f
                i in 40..75 -> 0.501f to 0.004f
                i in 120..155 -> 0.502f to 0.005f
                i in 180..195 -> 0.520f to 0.025f
                else -> 0.515f to 0.014f
            }
            SleepEpoch(
                id = i.toLong() + 1,
                sessionId = 1L,
                timestampMillis = baseMs + i * EPOCH_DURATION_MS,
                stage = SleepStage.UNKNOWN,
                movementMagnitude = computeSonarZScore(peak, stats),
                movementVariability = rawStd / maxOf(stats.stdDev, 0.005f)
            )
        }

        val result = AdaptiveStageClassifier().finalizeTrackedEpochs(
            epochs = epochs,
            mode = TrackingMode.SONAR
        )
        val sleep = result.epochs.filter { it.stage != SleepStage.AWAKE }
        val deepPct = sleep.count { it.stage == SleepStage.DEEP } * 100f / sleep.size
        assertTrue("Expected sonar deep% in 10..40, got $deepPct", deepPct in 10f..40f)
    }
}
