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
    fun flatNightstandSignalFlagsLowMovementAndAssignsUnknownInsteadOfLight() {
        val flatEpochs = List(60) { i ->
            epoch(i, mag = 0.002f + (i % 3) * 0.0004f, variab = 0.001f)
        }

        val result = classifier.finalizeTrackedEpochs(
            epochs = flatEpochs,
            mode = TrackingMode.ACCELEROMETER,
            placement = PhonePlacement.NIGHTSTAND
        )

        assertThat(result.lowMovementSignal).isTrue()
        // F-1: flat signal means "asleep, stage not estimable", never fake 100% LIGHT.
        assertThat(result.epochs.map { it.stage }.toSet()).containsExactly(SleepStage.UNKNOWN)
    }

    @Test
    fun flatSignalKeepsAwakeEpochsAwake() {
        val flatEpochs = List(60) { i ->
            epoch(
                i,
                mag = 0.002f + (i % 3) * 0.0004f,
                variab = 0.001f,
                stage = if (i == 10) SleepStage.AWAKE else SleepStage.LIGHT
            )
        }

        val result = classifier.finalizeTrackedEpochs(flatEpochs)

        assertThat(result.lowMovementSignal).isTrue()
        assertThat(result.epochs[10].stage).isEqualTo(SleepStage.AWAKE)
        assertThat(result.epochs.count { it.stage == SleepStage.UNKNOWN }).isEqualTo(59)
    }

    @Test
    fun realNightFlatSequenceIsStagesNotEstimated() {
        // Real-night shape: median ~0.0018, IQR ~0.0003 (audit F-1).
        val mags = floatArrayOf(0.0016f, 0.0018f, 0.0020f, 0.0017f, 0.0019f)
        val epochs = List(800) { i ->
            epoch(i, mag = mags[i % mags.size], variab = 0.0013f, stage = SleepStage.LIGHT)
        }

        assertThat(AdaptiveStageClassifier.isFlatMovementSignal(epochs)).isTrue()
        assertThat(AdaptiveStageClassifier.stagesNotEstimated(epochs)).isTrue()

        val result = classifier.finalizeTrackedEpochs(epochs)
        assertThat(result.lowMovementSignal).isTrue()
        assertThat(result.epochs.map { it.stage }.toSet()).containsExactly(SleepStage.UNKNOWN)
        // Retroactive: a pre-F-1 stored 100%-LIGHT night is also not-estimated.
        assertThat(AdaptiveStageClassifier.stagesNotEstimated(epochs)).isTrue()
    }

    @Test
    fun allUnknownEpochsAreStagesNotEstimatedWithoutFlatSignal() {
        val epochs = List(60) { i ->
            epoch(i, mag = 0.05f, variab = 0.02f, stage = SleepStage.UNKNOWN)
        }

        assertThat(AdaptiveStageClassifier.isFlatMovementSignal(epochs)).isFalse()
        assertThat(AdaptiveStageClassifier.stagesNotEstimated(epochs)).isTrue()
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

    @Test
    fun emptyCorroborationLeavesPostProcessedStagesUnchanged() {
        val epochs = List(60) { i -> epoch(i, 0.03f, 0.01f, stage = if (i < 40) SleepStage.DEEP else SleepStage.LIGHT) }

        val baseline = classifier.postProcessStages(epochs)
        val withEmpty = classifier.postProcessStages(epochs, corroboration = emptyMap())

        assertThat(withEmpty).isEqualTo(baseline)
    }

    @Test
    fun nonExcludedArousalBurstsDemoteDeepWhileExcludedEventsAreIgnored() {
        val epochs = List(40) { i -> epoch(i, 0.02f, 0.005f, stage = SleepStage.DEEP) }
        val activeSnore = dev.vic41148.somn.core.domain.model.AudioEvent(
            sessionId = 1L,
            timestampMillis = epochs[20].timestampMillis,
            durationSeconds = 60,
            type = dev.vic41148.somn.core.domain.model.AudioEventType.SNORE,
            intensityDecibels = 62,
            excludedFromStats = false
        )
        val excludedSnore = activeSnore.copy(excludedFromStats = true)

        val withActive = classifier.postProcessStages(
            epochs,
            corroboration = AdaptiveStageClassifier.buildCorroborationMap(epochs, listOf(activeSnore))
        )
        val withExcluded = classifier.postProcessStages(
            epochs,
            corroboration = AdaptiveStageClassifier.buildCorroborationMap(epochs, listOf(excludedSnore))
        )

        assertThat(withActive[20].stage).isEqualTo(SleepStage.LIGHT)
        assertThat(withExcluded[20].stage).isEqualTo(SleepStage.DEEP)
    }

    @Test
    fun slowSteadyBreathingReinforcesSustainedDeepRun() {
        val epochs = List(40) { i -> epoch(i, 0.04f, 0.01f, stage = SleepStage.LIGHT) }
        val corroboration = epochs.associate { e ->
            e.timestampMillis to EpochCorroborationSignal(
                timestampMillis = e.timestampMillis,
                breathingRateBrpm = 12f,
                breathingIntervalCv = 0.06f,
                breathingConfidence = 0.70f
            )
        }

        val result = classifier.postProcessStages(epochs, onsetMillis = epochs.first().timestampMillis, corroboration = corroboration)

        assertThat(result.count { it.stage == SleepStage.DEEP }).isAtLeast(30)
    }

    @Test
    fun irregularBreathingSupportsRemOnlyAfterEarlyRemSuppressionWindow() {
        // 150 epochs = 75 min; first 55 min = 110 epochs.
        val epochs = List(150) { i -> epoch(i, 0.04f, 0.01f, stage = SleepStage.LIGHT) }
        val onset = epochs.first().timestampMillis
        val corroboration = epochs.associate { e ->
            e.timestampMillis to EpochCorroborationSignal(
                timestampMillis = e.timestampMillis,
                breathingRateBrpm = 16f,
                breathingIntervalCv = 0.28f,
                breathingConfidence = 0.60f
            )
        }

        val result = classifier.postProcessStages(epochs, onsetMillis = onset, corroboration = corroboration)

        assertThat(result.take(110).none { it.stage == SleepStage.REM }).isTrue()
        assertThat(result.drop(110).all { it.stage == SleepStage.REM }).isTrue()
    }
}
