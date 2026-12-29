package dev.vic41148.somn.core.audio.sensor

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.sqrt

data class VectorEpochFeatures(
    val vecRms: Float,
    val deltaThetaMaxDeg: Float,
    val featureVersion: Int = VectorMovementTracker.FEATURE_VERSION_SHADOW_V2
)

/**
 * Shadow-mode 3-axis vector movement tracker (4.5 / PILLOW_CALIBRATION_RESEARCH §3, §6.2).
 *
 * Tracks a fast EMA gravity vector `(gx, gy, gz)` ([VECTOR_TAU_MS] = 2.0 s) to measure
 * residual vector RMS and maximum gravity-vector tilt angle delta per epoch — capturing
 * pure rotations/tilts that scalar `|sqrt(x^2+y^2+z^2) - g|` misses. Uses its own 2 s
 * time constant instead of `GravityBaseline.TAU_MS` (120 s) so a permanent mattress tilt
 * settles promptly instead of smearing an exponential tail across 6+ minutes of still
 * epochs (`featureVersion = 2`). Runs in shadow mode only; scalar classification stays
 * untouched until field nights are analyzed.
 */
class VectorMovementTracker {

    private var gx = 0f
    private var gy = 0f
    private var gz = 0f
    private var initialized = false
    private var firstTimestampNanos = 0L
    private var lastTimestampNanos = 0L
    private var initSumX = 0.0
    private var initSumY = 0.0
    private var initSumZ = 0.0
    private var initCount = 0

    private var sumSqResidual = 0.0
    private var sampleCount = 0
    private var maxDeltaThetaDeg = 0.0

    fun sample(x: Float, y: Float, z: Float, timestampNanos: Long) {
        val normA = sqrt((x * x + y * y + z * z).toDouble())
        if (!initialized) {
            if (normA !in GravityBaseline.MIN_SEED_MAGNITUDE.toDouble()..GravityBaseline.MAX_SEED_MAGNITUDE.toDouble()) {
                return
            }
            gx = x
            gy = y
            gz = z
            initialized = true
            firstTimestampNanos = timestampNanos
            lastTimestampNanos = timestampNanos
            initSumX = x.toDouble()
            initSumY = y.toDouble()
            initSumZ = z.toDouble()
            initCount = 1
            sampleCount++
            return
        }

        val rx = (x - gx).toDouble()
        val ry = (y - gy).toDouble()
        val rz = (z - gz).toDouble()
        sumSqResidual += rx * rx + ry * ry + rz * rz
        sampleCount++

        val normG = sqrt((gx * gx + gy * gy + gz * gz).toDouble())
        if (normA > EPS && normG > EPS) {
            val dot = x.toDouble() * gx + y.toDouble() * gy + z.toDouble() * gz
            val cosTheta = (dot / (normA * normG)).coerceIn(-1.0, 1.0)
            val thetaDeg = acos(cosTheta) * (180.0 / PI)
            if (thetaDeg > maxDeltaThetaDeg) {
                maxDeltaThetaDeg = thetaDeg
            }
        }

        if (normA in GravityBaseline.MIN_PLAUSIBLE_MAGNITUDE.toDouble()..GravityBaseline.MAX_PLAUSIBLE_MAGNITUDE.toDouble()) {
            val elapsedMs = (timestampNanos - firstTimestampNanos) / 1_000_000L
            if (elapsedMs < GravityBaseline.INITIAL_WINDOW_MS) {
                initSumX += x.toDouble()
                initSumY += y.toDouble()
                initSumZ += z.toDouble()
                initCount++
                gx = (initSumX / initCount).toFloat()
                gy = (initSumY / initCount).toFloat()
                gz = (initSumZ / initCount).toFloat()
            } else {
                val dtMs = ((timestampNanos - lastTimestampNanos) / 1_000_000L)
                    .coerceIn(1L, GravityBaseline.MAX_DT_MS)
                val alpha = (1.0 - exp(-dtMs.toDouble() / VECTOR_TAU_MS)).toFloat()
                gx += alpha * (x - gx)
                gy += alpha * (y - gy)
                gz += alpha * (z - gz)
            }
            lastTimestampNanos = timestampNanos
        }
    }

    /**
     * Returns epoch features and resets per-epoch accumulators while keeping the gravity baseline.
     *
     * F-8: until the gravity EMA settles ([WARMUP_MS] after the first sample) the residual
     * reflects put-down decay (11.85 -> 4.38 in the audited night), not movement, so warmup
     * epochs report null instead of polluting the shadow research data.
     */
    fun consumeEpochFeatures(): VectorEpochFeatures? {
        if (sampleCount == 0) return null
        val vecRms = sqrt(sumSqResidual / sampleCount).toFloat()
        val deltaTheta = maxDeltaThetaDeg.toFloat()
        sumSqResidual = 0.0
        sampleCount = 0
        maxDeltaThetaDeg = 0.0
        val elapsedMs = if (initialized) (lastTimestampNanos - firstTimestampNanos) / 1_000_000L else 0L
        if (elapsedMs < WARMUP_MS) return null
        return VectorEpochFeatures(
            vecRms = vecRms,
            deltaThetaMaxDeg = deltaTheta,
            featureVersion = FEATURE_VERSION_SHADOW_V2
        )
    }

    fun reset() {
        gx = 0f
        gy = 0f
        gz = 0f
        initialized = false
        firstTimestampNanos = 0L
        lastTimestampNanos = 0L
        initSumX = 0.0
        initSumY = 0.0
        initSumZ = 0.0
        initCount = 0
        sumSqResidual = 0.0
        sampleCount = 0
        maxDeltaThetaDeg = 0.0
    }

    companion object {
        const val FEATURE_VERSION_SHADOW_V1 = 1
        const val FEATURE_VERSION_SHADOW_V2 = 2

        /** Fast 2s gravity-vector EMA (~0.08 Hz HPF) avoids multi-minute post-tilt smear. */
        const val VECTOR_TAU_MS = 2_000.0

        /** Gravity EMA warmup (15 * tau): shadow features stay null until initial settle (F-8). */
        const val WARMUP_MS = 30_000L

        private const val EPS = 1e-9
    }
}
