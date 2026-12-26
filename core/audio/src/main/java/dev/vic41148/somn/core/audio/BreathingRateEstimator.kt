package dev.vic41148.somn.core.audio

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Breathing rate estimate produced by [BreathingRateEstimator] (3.6 / F06).
 *
 * @property brpm breaths per minute in 4..25
 * @property confidence normalized autocorrelation peak in 0..1
 * @property intervalCv breath-interval coefficient of variation (stdDev / mean),
 * null when fewer than 4 prominent breath intervals exist in the window
 */
data class BreathingEstimate(
    val brpm: Int,
    val confidence: Float,
    val intervalCv: Float?
)

/**
 * Estimates breathing rate from audio via 20 Hz RMS envelope autocorrelation
 * with octave tie-break and breath-interval CV (3.6 / F06).
 *
 * Uses a fixed [FloatArray] circular ring buffer (zero boxing, O(1) append).
 */
class BreathingRateEstimator {

    companion object {
        const val WINDOW_SAMPLES = 800 // 50 ms at 16 kHz (20 Hz envelope)
        const val ENVELOPE_HZ = AudioCollector.SAMPLE_RATE / WINDOW_SAMPLES // 20 Hz
        const val HISTORY_MAX_WINDOWS = 1200 // 60 s at 20 Hz
        const val MIN_HISTORY_WINDOWS = 600 // 30 s at 20 Hz
        const val SMOOTHING_HALF_WINDOW = 2 // 5-sample (250 ms) moving average

        // Lag bounds at 20 Hz: 48 (2.4 s = 25 bpm) .. 300 (15.0 s = 4 bpm).
        const val MIN_LAG = 48
        const val MAX_LAG = 300
        const val MIN_BREATH_SPACING = 40 // 2.0 s minimum spacing for CV peak tracker

        const val NOISE_FLOOR_RMS = 5.0
        const val MIN_MODULATION_RATIO = 0.05
        const val MIN_CONFIDENCE = 0.30f
        const val OCTAVE_EPSILON = 0.08f
        const val MIN_BRPM = 4
        const val MAX_BRPM = 25
    }

    private val ring = FloatArray(HISTORY_MAX_WINDOWS)
    private var writeIndex = 0
    private var filled = 0

    /** Clears accumulated envelope history between sleep sessions. */
    fun reset() {
        writeIndex = 0
        filled = 0
    }

    /**
     * @return Breaths per minute estimate, or null if signal is weak or unperiodic.
     */
    fun estimateBrpm(buffer: ShortArray): Int? = estimateDetailed(buffer)?.brpm

    /**
     * Feeds [buffer] into the 20 Hz envelope ring and returns the latest
     * autocorrelation estimate with confidence and interval CV, or null when
     * insufficient history or confidence falls below [MIN_CONFIDENCE].
     */
    fun estimateDetailed(buffer: ShortArray): BreathingEstimate? {
        val chunks = buffer.size / WINDOW_SAMPLES
        if (chunks == 0) return null

        for (i in 0 until chunks) {
            var sumSquare = 0.0
            val start = i * WINDOW_SAMPLES
            val end = start + WINDOW_SAMPLES
            for (j in start until end) {
                val sample = buffer[j].toDouble()
                sumSquare += sample * sample
            }
            ring[writeIndex] = sqrt(sumSquare / WINDOW_SAMPLES).toFloat()
            writeIndex = (writeIndex + 1) % HISTORY_MAX_WINDOWS
            if (filled < HISTORY_MAX_WINDOWS) filled++
        }

        if (filled < MIN_HISTORY_WINDOWS) return null

        // Linearize oldest -> newest into a contiguous array.
        val linear = FloatArray(filled)
        val startIdx = if (filled < HISTORY_MAX_WINDOWS) 0 else writeIndex
        for (i in 0 until filled) {
            linear[i] = ring[(startIdx + i) % HISTORY_MAX_WINDOWS]
        }

        // Light 5-sample (250 ms) moving average to smooth carrier ripple.
        val smoothed = FloatArray(filled)
        for (i in 0 until filled) {
            val lo = max(0, i - SMOOTHING_HALF_WINDOW)
            val hi = min(filled - 1, i + SMOOTHING_HALF_WINDOW)
            var sum = 0.0
            for (j in lo..hi) sum += linear[j]
            smoothed[i] = (sum / (hi - lo + 1)).toFloat()
        }

        var meanSum = 0.0
        for (v in smoothed) meanSum += v
        val mean = meanSum / filled
        if (mean < NOISE_FLOOR_RMS) return null

        var varSum = 0.0
        val centered = DoubleArray(filled)
        for (i in 0 until filled) {
            val d = smoothed[i] - mean
            centered[i] = d
            varSum += d * d
        }
        val stdDev = sqrt(varSum / filled)
        if (stdDev / mean < MIN_MODULATION_RATIO) return null

        val maxLagAllowed = min(MAX_LAG, filled / 2)
        if (maxLagAllowed <= MIN_LAG + 1) return null

        val corr = FloatArray(maxLagAllowed + 1)
        for (lag in MIN_LAG..maxLagAllowed) {
            val limit = filled - lag
            var num = 0.0
            var e1 = 0.0
            var e2 = 0.0
            for (i in 0 until limit) {
                val a = centered[i]
                val b = centered[i + lag]
                num += a * b
                e1 += a * a
                e2 += b * b
            }
            val denom = sqrt(e1 * e2)
            corr[lag] = if (denom > 0.0) (num / denom).toFloat() else 0f
        }

        val peakLags = mutableListOf<Int>()
        for (lag in (MIN_LAG + 1) until maxLagAllowed) {
            val c = corr[lag]
            if (c >= corr[lag - 1] && c >= corr[lag + 1]) {
                peakLags.add(lag)
            }
        }
        if (peakLags.isEmpty()) {
            var best = MIN_LAG
            for (lag in (MIN_LAG + 1)..maxLagAllowed) {
                if (corr[lag] > corr[best]) best = lag
            }
            peakLags.add(best)
        }

        val maxCorr = peakLags.maxOf { corr[it] }
        if (maxCorr < MIN_CONFIDENCE) return null

        // Octave tie-break: pick the smallest local-peak lag within OCTAVE_EPSILON
        // of the global maximum so a true fundamental beats its 2x sub-harmonic.
        val bestLag = peakLags
            .sorted()
            .firstOrNull { corr[it] >= maxCorr - OCTAVE_EPSILON }
            ?: return null

        val brpm = ((60.0 * ENVELOPE_HZ) / bestLag).roundToInt()
        if (brpm !in MIN_BRPM..MAX_BRPM) return null

        return BreathingEstimate(
            brpm = brpm,
            confidence = maxCorr.coerceIn(0f, 1f),
            intervalCv = computeIntervalCv(centered, stdDev)
        )
    }

    /**
     * Computes breath-interval coefficient of variation (stdDev / mean) using
     * prominent peaks with trough re-arming. Returns null when fewer than 4
     * intervals are observed.
     */
    private fun computeIntervalCv(centered: DoubleArray, stdDev: Double): Float? {
        val highThresh = 0.35 * stdDev
        val lowThresh = -0.15 * stdDev
        val peakIndices = mutableListOf<Int>()

        var armed = true
        var i = 1
        while (i < centered.size - 1) {
            val v = centered[i]
            if (!armed) {
                if (v <= lowThresh) armed = true
                i++
                continue
            }
            if (v >= highThresh && v >= centered[i - 1] && v >= centered[i + 1]) {
                if (peakIndices.isEmpty() || (i - peakIndices.last()) >= MIN_BREATH_SPACING) {
                    peakIndices.add(i)
                    armed = false
                }
            }
            i++
        }

        if (peakIndices.size < 5) return null
        val intervals = DoubleArray(peakIndices.size - 1) { idx ->
            (peakIndices[idx + 1] - peakIndices[idx]).toDouble() / ENVELOPE_HZ
        }
        val mean = intervals.average()
        if (mean <= 0.0) return null
        val variance = intervals.sumOf { (it - mean) * (it - mean) } / intervals.size
        return (sqrt(variance) / mean).toFloat().coerceAtLeast(0f)
    }
}
