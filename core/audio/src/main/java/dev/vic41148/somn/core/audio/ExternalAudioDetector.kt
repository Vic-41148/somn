package dev.vic41148.somn.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM helper estimating syllabic-rate envelope modulation (3–6 Hz) to help
 * distinguish continuous speech/TV/podcast audio from steady noise or slow
 * breathing/snoring cycles (4.4 / F03).
 */
object ExternalAudioDetector {

    private const val FRAME_MS = 20
    private const val MIN_MOD_HZ = 0.5
    private const val MAX_MOD_HZ = 12.0
    private const val MOD_STEP_HZ = 0.5
    private const val SYLLABIC_MIN_HZ = 3.0
    private const val SYLLABIC_MAX_HZ = 6.0
    private const val EPS = 1e-9

    /**
     * Returns the fraction of low-frequency (0.5–12.0 Hz) RMS-envelope modulation
     * power concentrated in the 3.0–6.0 Hz syllabic band, coerced to `0f..1f`.
     * Returns `0f` for buffers shorter than 1 second or near-silent input.
     */
    fun computeSyllabicModulationIndex(
        pcm: ShortArray,
        sampleRate: Int = AudioCollector.SAMPLE_RATE
    ): Float {
        if (sampleRate <= 0 || pcm.size < sampleRate) return 0f
        val frameSize = (sampleRate * FRAME_MS) / 1000
        if (frameSize <= 0) return 0f
        val frameCount = pcm.size / frameSize
        if (frameCount < 4) return 0f

        val env = DoubleArray(frameCount)
        var mean = 0.0
        for (f in 0 until frameCount) {
            var sumSq = 0.0
            val start = f * frameSize
            for (i in 0 until frameSize) {
                val s = pcm[start + i].toDouble()
                sumSq += s * s
            }
            val rms = sqrt(sumSq / frameSize)
            env[f] = rms
            mean += rms
        }
        mean /= frameCount

        var variance = 0.0
        for (f in 0 until frameCount) {
            val centered = env[f] - mean
            env[f] = centered
            variance += centered * centered
        }
        if (variance <= EPS) return 0f

        val envRate = sampleRate.toDouble() / frameSize.toDouble()
        var syllabicPower = 0.0
        var totalPower = 0.0
        var freq = MIN_MOD_HZ
        while (freq <= MAX_MOD_HZ + 1e-9) {
            var re = 0.0
            var im = 0.0
            val omega = 2.0 * PI * freq / envRate
            for (n in 0 until frameCount) {
                val angle = omega * n
                re += env[n] * cos(angle)
                im -= env[n] * sin(angle)
            }
            val power = re * re + im * im
            totalPower += power
            if (freq >= SYLLABIC_MIN_HZ - 1e-9 && freq <= SYLLABIC_MAX_HZ + 1e-9) {
                syllabicPower += power
            }
            freq += MOD_STEP_HZ
        }

        if (totalPower <= EPS) return 0f
        return (syllabicPower / totalPower).toFloat().coerceIn(0f, 1f)
    }
}
