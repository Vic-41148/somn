package dev.vic41148.somn.core.audio

import kotlin.math.log10
import kotlin.math.max

/**
 * Rolling 20th-percentile ambient noise floor tracker (3.5 / F01).
 * Uses a fixed [FloatArray] ring buffer and reusable scratch array to avoid
 * per-buffer allocations and Short/Float boxing on the overnight audio thread.
 */
class AdaptiveNoiseFloor(
    private val capacity: Int = RING_CAPACITY,
    private val warmupSamples: Int = WARMUP_SAMPLES,
    private val recomputeStride: Int = RECOMPUTE_STRIDE
) {
    companion object {
        const val RING_CAPACITY = 400 // ~100 s at 4 Hz (250 ms sub-windows)
        const val WARMUP_SAMPLES = 60 // 15 s at 4 Hz
        const val RECOMPUTE_STRIDE = 4 // <= 1 Hz recompute at 4 Hz input
        const val FLOOR_PERCENTILE = 0.20f

        fun snoreIntensityScale(peakDbOverFloor: Double): Int = when {
            peakDbOverFloor < 15.0 -> 1
            peakDbOverFloor < 20.0 -> 2
            peakDbOverFloor < 25.0 -> 3
            peakDbOverFloor < 30.0 -> 4
            else -> 5
        }
    }

    private val ring = FloatArray(capacity)
    private val scratch = FloatArray(capacity)
    private var writeIndex = 0
    private var filled = 0
    private var pushesSinceRecompute = 0

    private var baseFloorRms: Float? = null
    var currentFloorRms: Float = 1f
        private set

    val isReady: Boolean
        get() = baseFloorRms != null

    fun reset() {
        writeIndex = 0
        filled = 0
        pushesSinceRecompute = 0
        baseFloorRms = null
        currentFloorRms = 1f
    }

    /**
     * Records a 250 ms sub-window RMS sample. When [frozen] is true (an audio
     * episode is open after warm-up), the ring and floor remain untouched so
     * sustained snoring or TV audio never pulls the ambient baseline upward.
     */
    fun push(rms: Float, frozen: Boolean = false) {
        if (frozen) return
        val safeRms = max(rms, 1f)
        ring[writeIndex] = safeRms
        writeIndex = (writeIndex + 1) % capacity
        if (filled < capacity) filled++
        pushesSinceRecompute++

        if (filled >= warmupSamples && (!isReady || pushesSinceRecompute >= recomputeStride)) {
            pushesSinceRecompute = 0
            val p20 = computePercentile20()
            val base = baseFloorRms
            if (base == null) {
                baseFloorRms = p20
                currentFloorRms = p20
            } else {
                currentFloorRms = p20.coerceIn(base / 4f, base * 2f)
            }
        }
    }

    fun dbOverFloor(rms: Float): Double {
        val safeRms = max(rms, 1f)
        val safeFloor = max(currentFloorRms, 1f)
        return 20.0 * log10((safeRms / safeFloor).toDouble())
    }

    private fun computePercentile20(): Float {
        ring.copyInto(scratch, destinationOffset = 0, startIndex = 0, endIndex = filled)
        scratch.sort(fromIndex = 0, toIndex = filled)
        val idx = ((filled - 1) * FLOOR_PERCENTILE).toInt().coerceIn(0, filled - 1)
        return scratch[idx]
    }
}
