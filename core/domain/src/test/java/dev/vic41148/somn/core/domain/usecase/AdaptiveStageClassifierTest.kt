package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import org.junit.Test

class AdaptiveStageClassifierTest {

    private val classifier = AdaptiveStageClassifier()
    private val baseMs = 1_700_000_000_000L

    private fun epoch(i: Int, mag: Float, variab: Float, stage: SleepStage = SleepStage.DEEP) =
        SleepEpoch(
            id = i.toLong() + 1,
            sessionId = 1L,
            timestampMillis = baseMs + i * EPOCH_DURATION_MS,
            stage = stage,
            movementMagnitude = mag,
            movementVariability = variab
        )

    @Test
    fun flatNightstandSignalFlagsLowMovementAndAssignsLightInsteadOfDeep() {
        val flatEpochs = List(60) { i ->
            epoch(i, mag = 0.002f + (i % 3) * 0.0004f, variab = 0.001f)
        }

        val result = classifier.finalizeTrackedEpochs(
            epochs = flatEpochs,
            mode = TrackingMode.ACCELEROMETER,
            placement = PhonePlacement.NIGHTSTAND
        )

        assertThat(result.lowMovementSignal).isTrue()
        assertThat(result.epochs.map { it.stage }.toSet()).containsExactly(SleepStage.LIGHT)
    }

    @Test
    fun dampedBedNightAvoidsSaturatingAtNinetyNinePercentDeep() {
        // Simulates a damped Pixel/mattress night where every sample is < 0.05 m/s^2
        // (the old fixed threshold scored 100% DEEP).
        val epochs = (0 until 240).map { i ->
            val (mag, variab) = when {
                i in 0..9 -> 0.040f to 0.020f // settling into bed
                i in 40..75 -> 0.008f to 0.003f // sustained deep stillness (~18 min)
                i in 120..155 -> 0.009f to 0.004f // second deep cycle (~18 min)
                i in 180..195 -> 0.020f to 0.015f // REM-like variability
                else -> 0.018f to 0.009f // light sleep
            }
            epoch(i, mag, variab, stage = SleepStage.DEEP)
        }

        val result = classifier.finalizeTrackedEpochs(
            epochs = epochs,
            mode = TrackingMode.ACCELEROMETER,
            placement = PhonePlacement.MATTRESS
        )

        assertThat(result.lowMovementSignal).isFalse()
        val sleepEpochs = result.epochs.filter { it.stage != SleepStage.AWAKE }
        val deepPct = sleepEpochs.count { it.stage == SleepStage.DEEP } * 100f / sleepEpochs.size
        assertThat(deepPct).isGreaterThan(10f)
        assertThat(deepPct).isLessThan(45f)
    }

    @Test
    fun underPillowPlacementScalesThresholdsForDampedMotion() {
        val epochs = (0 until 20).map { i ->
            if (i < 5) epoch(i, mag = 0.09f, variab = 0.04f)
            else epoch(i, mag = 0.01f, variab = 0.004f)
        }

        val underPillow = classifier.classifyAdaptive(epochs, TrackingMode.ACCELEROMETER, PhonePlacement.UNDER_PILLOW)
        val mattress = classifier.classifyAdaptive(epochs, TrackingMode.ACCELEROMETER, PhonePlacement.MATTRESS)

        assertThat(underPillow.epochs.take(5).all { it.stage == SleepStage.AWAKE }).isTrue()
        assertThat(mattress.epochs.take(5).all { it.stage == SleepStage.AWAKE }).isTrue()
    }

    @Test
    fun shortSessionBelowMinimumKeepsOriginalStages() {
        val shortEpochs = List(5) { i -> epoch(i, 0.01f, 0.002f, stage = SleepStage.DEEP) }

        val result = classifier.classifyAdaptive(shortEpochs)

        assertThat(result.lowMovementSignal).isFalse()
        assertThat(result.epochs.map { it.stage }).isEqualTo(shortEpochs.map { it.stage })
    }
}
