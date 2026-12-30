package dev.vic41148.somn.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class ShadowBreathingV2WindowResult(
    val brpm: Double?,
    val agreeingBands: Int,
    val bandCandidates: List<Double?>
)

data class ShadowBreathingV2Summary(
    val totalWindows: Int,
    val acceptedWindows: Int,
    val hasReliableNightSummary: Boolean,
    val medianBrpm: Double?,
    val p25Brpm: Double?,
    val p75Brpm: Double?,
    val bandPassCounts: List<Int>
) {
    fun toDiagnosticFields(): Map<String, Any?> = mapOf(
        "total_windows" to totalWindows,
        "accepted_windows" to acceptedWindows,
        "reliable_summary" to hasReliableNightSummary,
        "median_brpm" to medianBrpm,
        "p25_brpm" to p25Brpm,
        "p75_brpm" to p75Brpm,
        "band_pass_counts" to bandPassCounts
    )
}

/**
 * Shadow-only 4-subband passive breathing rate estimator (v0.2.9 Item 1.5).
 * Implements `PLAN-v029.md` §1.5 & `RESEARCH-v028-ACCURACY-pass1.md` §2.1:
 *  - Four 2nd-order Butterworth band-pass filters (cascaded 2× 1st/2nd-order biquads:
 *    HPF + LPF at 200-400, 400-800, 800-1600, 1600-3200 Hz, 16 kHz sample rate).
 *  - 10 Hz `log10(meanSquare + 1e-12)` envelopes (100 ms non-overlapping frames).
 *  - 600-frame (60 s) window, 300-frame (30 s) hop.
 *  - Reflect-padded 81-frame centred MA detrend -> 5-frame smooth -> +/-4*MAD clip -> zero mean.
 *  - Masked frames (movement / audio events) zeroed; band abstains if >50% masked.
 *  - ACF (lags 24..100, smallest peak within 0.08 of max) + Hann periodogram (NFFT=4096).
 *  - Harmonic-sum spectral concentration (f0 + 2*f0) and 2*f0 peak folding support bimodal
 *    inhale+exhale breathing envelopes without penalizing the second harmonic.
 *  - Band passes iff `acf >= 0.35 && concentration >= 0.40 && |bpmAcf - bpmPsd| <= 1.5`.
 *  - Window passes iff >= 2 bands agree within 1.5 bpm; emits iff 3 consecutive windows agree.
 */
class ShadowBreathingV2Estimator(
    private val sampleRate: Int = AudioCollector.SAMPLE_RATE
) {

    companion object {
        const val FRAME_SAMPLES = 1600 // 100 ms at 16 kHz
        const val ENVELOPE_HZ = 10.0
        const val WINDOW_FRAMES = 600 // 60 s
        const val HOP_FRAMES = 300 // 30 s
        const val DETREND_WINDOW = 81
        const val SMOOTH_WINDOW = 5
        const val MIN_LAG = 24 // 25 bpm
        const val MAX_LAG = 100 // 6 bpm
        const val OCTAVE_EPSILON = 0.08
        const val NFFT = 4096
        const val MIN_ACF = 0.35
        const val MIN_CONCENTRATION = 0.40
        const val MAX_BPM_DIFF = 1.5
        const val MIN_AGREEING_BANDS = 2
        const val CONSECUTIVE_WINDOWS_REQUIRED = 3
        const val MIN_NIGHT_ACCEPTED_WINDOWS = 20
        const val MAX_MASKED_FRACTION = 0.50
        private const val EPS = 1e-12
        private const val BAND_COUNT = 4

        private val BANDS_HZ = listOf(
            200.0 to 400.0,
            400.0 to 800.0,
            800.0 to 1600.0,
            1600.0 to 3200.0
        )

        private val HANN_WINDOW: DoubleArray = DoubleArray(WINDOW_FRAMES) { i ->
            0.5 * (1.0 - cos(2.0 * PI * i / (WINDOW_FRAMES - 1)))
        }
    }

    /** Direct-Form-II Transposed biquad filter section. */
    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        companion object {
            fun butterworthHighPass(fcHz: Double, fsHz: Double): Biquad {
                val omega = 2.0 * PI * fcHz / fsHz
                val sn = sin(omega)
                val cs = cos(omega)
                val alpha = sn / (2.0 * 0.7071067811865476)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 + cs) / 2.0) / a0,
                    b1 = (-(1.0 + cs)) / a0,
                    b2 = ((1.0 + cs) / 2.0) / a0,
                    a1 = (-2.0 * cs) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }

            fun butterworthLowPass(fcHz: Double, fsHz: Double): Biquad {
                val omega = 2.0 * PI * fcHz / fsHz
                val sn = sin(omega)
                val cs = cos(omega)
                val alpha = sn / (2.0 * 0.7071067811865476)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 - cs) / 2.0) / a0,
                    b1 = (1.0 - cs) / a0,
                    b2 = ((1.0 - cs) / 2.0) / a0,
                    a1 = (-2.0 * cs) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }
        }
    }

    private class BandFilter(lowHz: Double, highHz: Double, fsHz: Double) {
        private val hpf = Biquad.butterworthHighPass(lowHz, fsHz)
        private val lpf = Biquad.butterworthLowPass(highHz, fsHz)
        fun process(x: Double): Double = lpf.process(hpf.process(x))
        fun reset() {
            hpf.reset()
            lpf.reset()
        }
    }

    private val filters = BANDS_HZ.map { (lo, hi) -> BandFilter(lo, hi, sampleRate.toDouble()) }
    private val envRing = Array(BAND_COUNT) { DoubleArray(WINDOW_FRAMES) }
    private val maskRing = BooleanArray(WINDOW_FRAMES)
    private var ringWrite = 0
    private var ringFilled = 0
    private var framesSinceEval = 0

    // Partial-frame accumulator so arbitrary chunk sizes preserve sample alignment.
    private val bandSqSum = DoubleArray(BAND_COUNT)
    private var frameSampleCount = 0
    private var frameMasked = false

    private val recentWindowCandidates = ArrayDeque<Double?>(CONSECUTIVE_WINDOWS_REQUIRED)
    private val acceptedBrpms = mutableListOf<Double>()
    private val bandPassCounts = IntArray(BAND_COUNT)
    private var totalWindows = 0

    fun reset() {
        filters.forEach { it.reset() }
        envRing.forEach { it.fill(0.0) }
        maskRing.fill(false)
        ringWrite = 0
        ringFilled = 0
        framesSinceEval = 0
        bandSqSum.fill(0.0)
        frameSampleCount = 0
        frameMasked = false
        recentWindowCandidates.clear()
        acceptedBrpms.clear()
        bandPassCounts.fill(0)
        totalWindows = 0
    }

    /**
     * Feeds PCM samples (normalized to `-1..+1`). Returns a window result whenever
     * a 30-second hop completes after the first 60-second buffer fills.
     */
    fun processBuffer(samples: ShortArray, masked: Boolean = false): ShadowBreathingV2WindowResult? {
        if (samples.isEmpty()) return null
        val scale = 1.0 / 32768.0
        var lastResult: ShadowBreathingV2WindowResult? = null

        for (s in samples) {
            val x = s * scale
            if (masked) frameMasked = true
            for (b in 0 until BAND_COUNT) {
                val y = filters[b].process(x)
                bandSqSum[b] += y * y
            }
            frameSampleCount++
            if (frameSampleCount == FRAME_SAMPLES) {
                for (b in 0 until BAND_COUNT) {
                    val meanSq = bandSqSum[b] / FRAME_SAMPLES
                    envRing[b][ringWrite] = log10(meanSq + EPS)
                    bandSqSum[b] = 0.0
                }
                maskRing[ringWrite] = frameMasked
                frameMasked = false
                frameSampleCount = 0

                ringWrite = (ringWrite + 1) % WINDOW_FRAMES
                if (ringFilled < WINDOW_FRAMES) ringFilled++
                framesSinceEval++

                if (ringFilled == WINDOW_FRAMES && framesSinceEval >= HOP_FRAMES) {
                    framesSinceEval = 0
                    lastResult = evaluateWindow()
                }
            }
        }
        return lastResult
    }

    fun sessionSummary(): ShadowBreathingV2Summary {
        val sorted = acceptedBrpms.sorted()
        return ShadowBreathingV2Summary(
            totalWindows = totalWindows,
            acceptedWindows = sorted.size,
            hasReliableNightSummary = sorted.size >= MIN_NIGHT_ACCEPTED_WINDOWS,
            medianBrpm = if (sorted.isNotEmpty()) percentile(sorted, 0.50) else null,
            p25Brpm = if (sorted.isNotEmpty()) percentile(sorted, 0.25) else null,
            p75Brpm = if (sorted.isNotEmpty()) percentile(sorted, 0.75) else null,
            bandPassCounts = bandPassCounts.toList()
        )
    }

    private fun evaluateWindow(): ShadowBreathingV2WindowResult {
        totalWindows++
        val start = ringWrite // oldest index when full
        val masked = BooleanArray(WINDOW_FRAMES) { i -> maskRing[(start + i) % WINDOW_FRAMES] }
        val maskedCount = masked.count { it }
        val candidates = ArrayList<Double?>(BAND_COUNT)

        if (maskedCount.toDouble() / WINDOW_FRAMES <= MAX_MASKED_FRACTION) {
            for (b in 0 until BAND_COUNT) {
                val raw = DoubleArray(WINDOW_FRAMES) { i -> envRing[b][(start + i) % WINDOW_FRAMES] }
                val bpm = evaluateBand(raw, masked)
                if (bpm != null) bandPassCounts[b]++
                candidates.add(bpm)
            }
        } else {
            repeat(BAND_COUNT) { candidates.add(null) }
        }

        val passing = candidates.filterNotNull().sorted()
        var bestCluster = emptyList<Double>()
        for (center in passing) {
            val cluster = passing.filter { abs(it - center) <= MAX_BPM_DIFF }
            if (cluster.size > bestCluster.size) bestCluster = cluster
        }
        val windowCandidate = if (bestCluster.size >= MIN_AGREEING_BANDS) {
            percentile(bestCluster, 0.50)
        } else {
            null
        }

        if (recentWindowCandidates.size == CONSECUTIVE_WINDOWS_REQUIRED) {
            recentWindowCandidates.removeFirst()
        }
        recentWindowCandidates.addLast(windowCandidate)

        val emitted = if (recentWindowCandidates.size == CONSECUTIVE_WINDOWS_REQUIRED &&
            recentWindowCandidates.all { it != null }
        ) {
            val vals = recentWindowCandidates.filterNotNull().sorted()
            if (vals.last() - vals.first() <= MAX_BPM_DIFF) {
                val med = percentile(vals, 0.50)
                acceptedBrpms.add(med)
                med
            } else {
                null
            }
        } else {
            null
        }

        return ShadowBreathingV2WindowResult(
            brpm = emitted,
            agreeingBands = bestCluster.size,
            bandCandidates = candidates
        )
    }

    private fun interpolateMasked(raw: DoubleArray, masked: BooleanArray): DoubleArray? {
        val firstUnmasked = masked.indexOfFirst { !it }
        if (firstUnmasked < 0) return null
        if (masked.none { it }) return raw
        val filled = raw.copyOf()
        for (i in 0 until firstUnmasked) {
            filled[i] = raw[firstUnmasked]
        }
        var prev = firstUnmasked
        var i = firstUnmasked + 1
        while (i < filled.size) {
            if (!masked[i]) {
                prev = i
                i++
                continue
            }
            var next = i + 1
            while (next < filled.size && masked[next]) {
                next++
            }
            if (next >= filled.size) {
                for (j in i until filled.size) {
                    filled[j] = raw[prev]
                }
                break
            }
            val span = (next - prev).toDouble()
            val v0 = raw[prev]
            val v1 = raw[next]
            for (j in i until next) {
                val frac = (j - prev) / span
                filled[j] = v0 + (v1 - v0) * frac
            }
            prev = next
            i = next + 1
        }
        return filled
    }

    private fun evaluateBand(raw: DoubleArray, masked: BooleanArray): Double? {
        // 0. Linearly interpolate masked frames before moving-average filters to prevent spike leakage.
        val filled = interpolateMasked(raw, masked) ?: return null

        // 1. Reflect-padded 81-frame centred moving average detrend.
        val trend = reflectMovingAverage(filled, DETREND_WINDOW)
        val detrended = DoubleArray(filled.size) { i -> filled[i] - trend[i] }

        // 2. 5-frame centred smoothing.
        val smoothed = reflectMovingAverage(detrended, SMOOTH_WINDOW)

        // 3. +/-4 * MAD clip, remove mean, zero masked frames.
        val unmasked = ArrayList<Double>(smoothed.size)
        for (i in smoothed.indices) if (!masked[i]) unmasked.add(smoothed[i])
        if (unmasked.isEmpty()) return null
        val med = percentile(unmasked.sorted(), 0.50)
        val absDevs = unmasked.map { abs(it - med) }.sorted()
        val mad = percentile(absDevs, 0.50)
        val clip = if (mad > 0.0) 4.0 * mad else Double.POSITIVE_INFINITY

        val cleaned = DoubleArray(smoothed.size)
        var meanSum = 0.0
        var count = 0
        for (i in smoothed.indices) {
            if (!masked[i]) {
                val v = smoothed[i].coerceIn(med - clip, med + clip)
                cleaned[i] = v
                meanSum += v
                count++
            }
        }
        val mean = if (count > 0) meanSum / count else 0.0
        var varSum = 0.0
        for (i in cleaned.indices) {
            if (!masked[i]) {
                val d = cleaned[i] - mean
                cleaned[i] = d
                varSum += d * d
            } else {
                cleaned[i] = 0.0
            }
        }
        if (varSum <= EPS) return null

        // 4. Normalized ACF (lags 24..100, smallest local peak within 0.08 of max).
        val corr = DoubleArray(MAX_LAG + 1)
        for (lag in MIN_LAG..MAX_LAG) {
            val limit = cleaned.size - lag
            var num = 0.0
            var e1 = 0.0
            var e2 = 0.0
            for (i in 0 until limit) {
                val a = cleaned[i]
                val b = cleaned[i + lag]
                num += a * b
                e1 += a * a
                e2 += b * b
            }
            val denom = sqrt(e1 * e2)
            corr[lag] = if (denom > 0.0) num / denom else 0.0
        }
        val peakLags = mutableListOf<Int>()
        for (lag in (MIN_LAG + 1) until MAX_LAG) {
            val c = corr[lag]
            if (c >= corr[lag - 1] && c >= corr[lag + 1]) peakLags.add(lag)
        }
        if (peakLags.isEmpty()) {
            var best = MIN_LAG
            for (lag in (MIN_LAG + 1)..MAX_LAG) if (corr[lag] > corr[best]) best = lag
            peakLags.add(best)
        }
        val maxAcf = peakLags.maxOf { corr[it] }
        if (maxAcf < MIN_ACF) return null
        val bestLag = peakLags.sorted().firstOrNull { corr[it] >= maxAcf - OCTAVE_EPSILON } ?: return null
        val bpmAcf = (60.0 * ENVELOPE_HZ) / bestLag

        // 5. Hann periodogram (NFFT=4096).
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        for (i in cleaned.indices) re[i] = cleaned[i] * HANN_WINDOW[i]
        fftInPlace(re, im)

        val df = ENVELOPE_HZ / NFFT
        val loSearch = kotlin.math.ceil(0.10 / df).toInt().coerceAtLeast(1)
        val hiSearch = floor(0.42 / df).toInt().coerceAtMost(NFFT / 2)
        val loTotal = kotlin.math.ceil(0.067 / df).toInt().coerceAtLeast(1)
        val hiTotal = floor(1.0 / df).toInt().coerceAtMost(NFFT / 2)
        val hiHarmonic = floor(0.84 / df).toInt().coerceAtMost(hiTotal)

        val power = DoubleArray(hiTotal + 1)
        var peakBin = loSearch
        var peakPower = -1.0
        var totalPower = 0.0
        for (k in loTotal..hiTotal) {
            val p = re[k] * re[k] + im[k] * im[k]
            power[k] = p
            totalPower += p
            if (k in loSearch..hiSearch && p > peakPower) {
                peakPower = p
                peakBin = k
            }
        }
        if (totalPower <= EPS) return null
        val bandHalfBins = kotlin.math.round(0.025 / df).toInt()
        fun harmonicConcentration(f0Bin: Int): Double {
            val f0Lo = max(loTotal, f0Bin - bandHalfBins)
            val f0Hi = min(hiTotal, f0Bin + bandHalfBins)
            var narrowPower = 0.0
            for (k in f0Lo..f0Hi) narrowPower += power[k]
            val h2Bin = 2 * f0Bin
            if (h2Bin <= hiTotal) {
                val h2Lo = max(f0Hi + 1, h2Bin - bandHalfBins)
                val h2Hi = min(hiTotal, h2Bin + bandHalfBins)
                for (k in h2Lo..h2Hi) narrowPower += power[k]
            }
            return narrowPower / totalPower
        }

        // 6. Band acceptance gate (direct fundamental peak, then 2*f0 bimodal fallback).
        val bpmPsd = peakBin * df * 60.0
        val concentration = harmonicConcentration(peakBin)
        if (concentration >= MIN_CONCENTRATION && abs(bpmAcf - bpmPsd) <= MAX_BPM_DIFF) {
            return (bpmAcf + bpmPsd) / 2.0
        }

        var globalPeakBin = loSearch
        var globalPeakPower = -1.0
        for (k in loSearch..hiHarmonic) {
            if (power[k] > globalPeakPower) {
                globalPeakPower = power[k]
                globalPeakBin = k
            }
        }
        val impliedF0Bin = kotlin.math.round(globalPeakBin / 2.0).toInt()
        if (impliedF0Bin in loSearch..hiSearch) {
            val bpmPsdHalf = (globalPeakBin * df / 2.0) * 60.0
            val concHalf = harmonicConcentration(impliedF0Bin)
            if (concHalf >= MIN_CONCENTRATION && abs(bpmAcf - bpmPsdHalf) <= MAX_BPM_DIFF) {
                return (bpmAcf + bpmPsdHalf) / 2.0
            }
        }
        return null
    }

    private fun reflectMovingAverage(input: DoubleArray, window: Int): DoubleArray {
        val n = input.size
        val half = window / 2
        val out = DoubleArray(n)
        for (i in 0 until n) {
            var sum = 0.0
            for (k in -half..half) {
                var idx = i + k
                if (idx < 0) idx = -idx
                else if (idx >= n) idx = 2 * n - 2 - idx
                idx = idx.coerceIn(0, n - 1)
                sum += input[idx]
            }
            out[i] = sum / window
        }
        return out
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        if (sorted.size == 1) return sorted[0]
        val index = p.coerceIn(0.0, 1.0) * (sorted.size - 1)
        val lo = floor(index).toInt()
        val hi = kotlin.math.ceil(index).toInt()
        if (lo == hi) return sorted[lo]
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (index - lo)
    }

    /** Iterative radix-2 Cooley-Tukey FFT (NFFT must be a power of 2). */
    private fun fftInPlace(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            val half = len / 2
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
