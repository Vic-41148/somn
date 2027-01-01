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
        // Genuinely varying magnitudes (p90/p25 = 8x), so the flat guards stay
        // silent and only the all-UNKNOWN path marks stages as not estimated.
        // A constant magnitude at any level has no dynamic range and now flags
        // flat under the relative noise-floor guard (see P1 test below).
        val epochs = List(60) { i ->
            epoch(
                i,
                mag = if (i % 2 == 0) 0.005f else 0.04f,
                variab = if (i % 2 == 0) 0.002f else 0.02f,
                stage = SleepStage.UNKNOWN
            )
        }

        assertThat(AdaptiveStageClassifier.isFlatMovementSignal(epochs)).isFalse()
        assertThat(AdaptiveStageClassifier.stagesNotEstimated(epochs)).isTrue()
    }

    /**
     * Mirrors the report simulation at epoch level: 10 Hz gravity on z with
     * independent Gaussian noise per axis, deviation = | |a| - g | per sample,
     * epoch mean/population SD over 300 samples. The slow GravityBaseline only
     * tracks g + O(sigma^2 / g), which does not change the epoch-mean ratios.
     * [turnEveryEpochs] adds a 5 s, 0.5 m/s^2 square-wave z burst (echoing a
     * turn) starting 0 s into every Nth epoch from epoch 10 on.
     */
    private fun syntheticEpochs(
        sigma: Double,
        seed: Int,
        turnEveryEpochs: Int? = null,
        epochCount: Int = 960
    ): List<SleepEpoch> {
        val rnd = java.util.Random(seed.toLong())
        val gravity = 9.81
        return (0 until epochCount).map { e ->
            var sum = 0.0
            var sumSq = 0.0
            for (sample in 0 until 300) {
                val isTurnSample = turnEveryEpochs != null && e >= 10 &&
                    e % turnEveryEpochs == 10 % turnEveryEpochs && sample < 50
                val burst = if (isTurnSample) {
                    if (sample % 2 == 0) 0.5 else -0.5
                } else {
                    0.0
                }
                val ax = rnd.nextGaussian() * sigma
                val ay = rnd.nextGaussian() * sigma
                val az = gravity + burst + rnd.nextGaussian() * sigma
                val deviation = kotlin.math.abs(kotlin.math.sqrt(ax * ax + ay * ay + az * az) - gravity)
                sum += deviation
                sumSq += deviation * deviation
            }
            val mean = sum / 300.0
            val variance = (sumSq / 300.0 - mean * mean).coerceAtLeast(0.0)
            epoch(
                e,
                mag = mean.toFloat(),
                variab = kotlin.math.sqrt(variance).toFloat(),
                stage = SleepStage.LIGHT
            )
        }
    }

    @Test
    fun motionlessPhoneAtAnyNoiseLevelIsNeverScoredDeepOrRem() {
        // P1: with only the absolute floor, noisier MEMS chips bypassed it and
        // scored as 100% Deep, mostly Light, or partly REM with zero motion.
        // CLT over 300-sample epoch means keeps every stationary night at
        // p90/p25 ~= 1.09 and IQR/p50 ~= 0.06 regardless of sigma, so the
        // relative guard must flag all of these as low movement.
        for (sigma in listOf(0.005, 0.01, 0.02, 0.03, 0.04, 0.06, 0.10, 0.20)) {
            for (seed in listOf(1, 2, 3)) {
                val epochs = syntheticEpochs(sigma, seed)

                val result = classifier.finalizeTrackedEpochs(epochs)

                assertThat(AdaptiveStageClassifier.isFlatMovementSignal(epochs)).isTrue()
                assertThat(result.lowMovementSignal).isTrue()
                assertThat(result.epochs.count { it.stage == SleepStage.DEEP }).isEqualTo(0)
                assertThat(result.epochs.count { it.stage == SleepStage.REM }).isEqualTo(0)
                assertThat(result.epochs.all { it.stage == SleepStage.UNKNOWN }).isTrue()
            }
        }
    }

    @Test
    fun sparseTurnsAboveTheNoiseFloorKeepANightEstimated() {
        // Same stationary noise (sigma = 0.02 flags flat on its own, above)
        // plus sparse turn bursts: p90 and the IQR barely move, so only the
        // interior-spike rescue ([3.0x p25] epochs) keeps this night estimated.
        val epochs = syntheticEpochs(sigma = 0.02, seed = 1, turnEveryEpochs = 45)

        val result = classifier.finalizeTrackedEpochs(epochs)

        assertThat(AdaptiveStageClassifier.isFlatMovementSignal(epochs)).isFalse()
        assertThat(result.lowMovementSignal).isFalse()
        // Pre-post-processing, turn epochs classify AWAKE; post-processing then
        // merges each isolated single AWAKE epoch into LIGHT, so the finalized
        // night is estimated but no turn epoch stays DEEP.
        val classified = classifier.classifyAdaptive(epochs)
        assertThat(classified.epochs[55].stage).isEqualTo(SleepStage.AWAKE)
        assertThat(result.epochs[55].stage).isEqualTo(SleepStage.LIGHT)
        assertThat(result.epochs.count { it.stage == SleepStage.DEEP })
            .isLessThan(result.epochs.size)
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

    @Test
    fun midNightLiftMarkerStaysAwakeWhileRegularIsolatedAwakeStillSmooths() {
        val epochs = MutableList(30) { i ->
            epoch(i, mag = if (i % 2 == 0) 0.01f else 0.04f, variab = if (i % 2 == 0) 0.004f else 0.012f, stage = SleepStage.LIGHT)
                .copy(featureVersion = 2, vecRms = if (i % 2 == 0) 0.008f else 0.03f)
        }
        // Row 69 shape: discrete lift marker (mag=1.64f, var=1.0f, featureVersion=null).
        epochs[10] = SleepEpoch(
            id = 11L,
            sessionId = 1L,
            timestampMillis = baseMs + 10 * EPOCH_DURATION_MS,
            stage = SleepStage.AWAKE,
            movementMagnitude = 1.64f,
            movementVariability = 1.0f,
            vecRms = null,
            deltaThetaMaxDeg = null,
            featureVersion = null
        )
        // Regular single-epoch high-motion spike (featureVersion = 2, var != 1.0f) should still smooth to LIGHT.
        epochs[20] = SleepEpoch(
            id = 21L,
            sessionId = 1L,
            timestampMillis = baseMs + 20 * EPOCH_DURATION_MS,
            stage = SleepStage.AWAKE,
            movementMagnitude = 0.80f,
            movementVariability = 0.08f,
            vecRms = 0.50f,
            deltaThetaMaxDeg = null,
            featureVersion = 2
        )

        val result = classifier.finalizeTrackedEpochs(epochs)

        assertThat(result.lowMovementSignal).isFalse()
        assertThat(result.epochs[10].stage).isEqualTo(SleepStage.AWAKE)
        assertThat(result.epochs[20].stage).isEqualTo(SleepStage.LIGHT)
    }

    @Test
    fun weakMidNightLiftMarkerStaysAwakeOnNormalAndFlatNights() {
        val normalEpochs = MutableList(30) { i ->
            epoch(i, mag = if (i % 2 == 0) 0.01f else 0.04f, variab = if (i % 2 == 0) 0.004f else 0.012f, stage = SleepStage.LIGHT)
                .copy(featureVersion = 2, vecRms = if (i % 2 == 0) 0.008f else 0.03f)
        }
        val weakLift = SleepEpoch(
            id = 16L,
            sessionId = 1L,
            timestampMillis = baseMs + 15 * EPOCH_DURATION_MS,
            stage = SleepStage.LIGHT, // even if incoming stage was not yet AWAKE
            movementMagnitude = 0.12f,
            movementVariability = 1.0f,
            vecRms = null,
            deltaThetaMaxDeg = null,
            featureVersion = null
        )
        normalEpochs[15] = weakLift

        val normalResult = classifier.finalizeTrackedEpochs(normalEpochs)
        assertThat(normalResult.lowMovementSignal).isFalse()
        assertThat(normalResult.epochs[15].stage).isEqualTo(SleepStage.AWAKE)

        val flatEpochs = MutableList(60) { i ->
            epoch(i, mag = 0.002f + (i % 3) * 0.0004f, variab = 0.001f, stage = SleepStage.LIGHT)
        }
        flatEpochs[25] = weakLift.copy(id = 26L, timestampMillis = baseMs + 25 * EPOCH_DURATION_MS)

        val flatResult = classifier.finalizeTrackedEpochs(flatEpochs)
        assertThat(flatResult.lowMovementSignal).isTrue()
        assertThat(flatResult.epochs[25].stage).isEqualTo(SleepStage.AWAKE)
    }
}
