package dev.vic41148.somn.core.audio

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Full 60-second sonar calibration distribution (3.3 / F05). Storing quantiles
 * and spread alongside [mean] lets sonar epochs scale relative to room noise
 * instead of passing raw unscaled FFT deltas into accelerometer thresholds.
 */
data class SonarCalibrationStats(
    val mean: Float,
    val stdDev: Float,
    val p10: Float,
    val p90: Float,
    val sampleCount: Int
)

fun computeSonarCalibrationStats(samples: List<Float>): SonarCalibrationStats {
    if (samples.isEmpty()) {
        return SonarCalibrationStats(
            mean = 1f,
            stdDev = 0f,
            p10 = 1f,
            p90 = 1f,
            sampleCount = 0
        )
    }
    val mean = samples.average().toFloat()
    val variance = if (samples.size > 1) {
        samples.sumOf { ((it - mean) * (it - mean)).toDouble() } / (samples.size - 1)
    } else {
        0.0
    }
    val sorted = samples.sorted()
    return SonarCalibrationStats(
        mean = mean,
        stdDev = sqrt(variance).toFloat(),
        p10 = linearPercentile(sorted, 0.10f),
        p90 = linearPercentile(sorted, 0.90f),
        sampleCount = samples.size
    )
}

/** Candidate 1 (default): baseline-relative z-score |meanPeak - mean| / max(stdDev, eps). */
fun computeSonarZScore(
    meanPeak: Float,
    stats: SonarCalibrationStats,
    eps: Float = 0.005f
): Float = abs(meanPeak - stats.mean) / max(stats.stdDev, eps)

/** Candidate 2 (for offline D3 comparison): baseline ratio |meanPeak - baseline| / max(baseline, eps). */
fun computeSonarRatio(
    meanPeak: Float,
    baseline: Float,
    eps: Float = 0.005f
): Float = abs(meanPeak - baseline) / max(baseline, eps)

/** Candidate 3 (for offline D3 comparison): whole-night IQR normalization (p - p25) / max(p75 - p25, eps). */
fun computeSonarNightQuantile(
    peaks: List<Float>,
    eps: Float = 0.005f
): List<Float> {
    if (peaks.isEmpty()) return emptyList()
    val sorted = peaks.sorted()
    val p25 = linearPercentile(sorted, 0.25f)
    val p75 = linearPercentile(sorted, 0.75f)
    val spread = max(p75 - p25, eps)
    return peaks.map { (it - p25) / spread }
}

private fun linearPercentile(sorted: List<Float>, p: Float): Float {
    if (sorted.isEmpty()) return 0f
    if (sorted.size == 1) return sorted[0]
    val index = p.coerceIn(0f, 1f) * (sorted.size - 1)
    val lo = floor(index).toInt()
    val hi = ceil(index).toInt()
    if (lo == hi) return sorted[lo]
    val frac = index - lo
    return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
}
