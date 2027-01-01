package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepEpoch
import kotlin.math.max

/**
 * Shadow-only 3-state sleep movement classification (v0.2.9 Item 1.2).
 * Never alters visible SleepStage values stored in Room or shown in the UI.
 */
enum class ShadowThreeState { AWAKE, RESTLESS, STILL }

data class ShadowThreeStateSummary(
    val gatePassed: Boolean,
    val states: List<ShadowThreeState>,
    val awakeEpochs: Int,
    val restlessEpochs: Int,
    val stillEpochs: Int
)

/**
 * Pure Kotlin shadow 3-state classifier matching `PLAN-v029.md` §1.2:
 * movement = null/non-finite `vecRms` OR `vecRms > 4 * p25Settled` OR `deltaThetaMaxDeg > 0.5`.
 * Over a centred 10-epoch (5-minute) window, >= 60% movement -> AWAKE,
 * else current epoch moving -> RESTLESS, else STILL.
 */
object ShadowThreeStateClassifier {

    const val MOVEMENT_MULTIPLIER = AdaptiveStageClassifier.SHADOW_MOVEMENT_MULTIPLIER
    const val TILT_DEG_THRESHOLD = AdaptiveStageClassifier.SHADOW_TILT_DEG_THRESHOLD
    const val AWAKE_WINDOW_SHARE = 0.6f
    const val WINDOW_EPOCHS = 10
    private const val VEC_FLOOR = 1e-6f

    fun classify(
        epochs: List<SleepEpoch>,
        gate: ShadowVectorGateResult = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
    ): ShadowThreeStateSummary {
        if (!gate.passed || epochs.isEmpty()) {
            return ShadowThreeStateSummary(
                gatePassed = false,
                states = emptyList(),
                awakeEpochs = 0,
                restlessEpochs = 0,
                stillEpochs = 0
            )
        }
        val sorted = epochs.sortedBy { it.timestampMillis }
        val threshold = MOVEMENT_MULTIPLIER * max(gate.p25Settled, VEC_FLOOR)
        val movement = BooleanArray(sorted.size) { i ->
            val v = sorted[i].vecRms
            val tilt = sorted[i].deltaThetaMaxDeg ?: 0f
            v == null || !v.isFinite() || v > threshold || tilt > TILT_DEG_THRESHOLD
        }
        var awake = 0
        var restless = 0
        var still = 0
        val states = List(sorted.size) { i ->
            val start = maxOf(0, i - WINDOW_EPOCHS / 2)
            val endInclusive = minOf(sorted.lastIndex, i + (WINDOW_EPOCHS - 1) / 2)
            var movingCount = 0
            for (j in start..endInclusive) {
                if (movement[j]) movingCount++
            }
            val frac = movingCount.toFloat() / (endInclusive - start + 1).toFloat()
            when {
                frac >= AWAKE_WINDOW_SHARE -> {
                    awake++
                    ShadowThreeState.AWAKE
                }
                movement[i] -> {
                    restless++
                    ShadowThreeState.RESTLESS
                }
                else -> {
                    still++
                    ShadowThreeState.STILL
                }
            }
        }
        return ShadowThreeStateSummary(
            gatePassed = true,
            states = states,
            awakeEpochs = awake,
            restlessEpochs = restless,
            stillEpochs = still
        )
    }
}
