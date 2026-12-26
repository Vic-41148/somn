package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Test

class PostProcessStagesTest {

    private val classifier = AdaptiveStageClassifier()
    private val baseMs = 1_700_000_000_000L

    private fun epochsFrom(stages: List<SleepStage>): List<SleepEpoch> =
        stages.mapIndexed { i, stage ->
            SleepEpoch(
                id = i.toLong() + 1,
                sessionId = 1L,
                timestampMillis = baseMs + i * EPOCH_DURATION_MS,
                stage = stage,
                movementMagnitude = 0.02f,
                movementVariability = 0.01f
            )
        }

    @Test
    fun suppressesDeepBeforeOnsetAndRemInFirstFiftyFiveMinutes() {
        // 10 awake/deep pre-onset epochs, then onset at index 10 (6+ still epochs),
        // then REM at index 20 (5 min post-onset -> suppressed) and index 130 (60 min -> kept).
        val stages = MutableList(150) { SleepStage.LIGHT }
        stages[0] = SleepStage.AWAKE
        stages[1] = SleepStage.DEEP // pre-onset DEEP -> LIGHT
        stages[2] = SleepStage.AWAKE
        for (i in 20..25) stages[i] = SleepStage.REM // early REM -> LIGHT
        for (i in 130..136) stages[i] = SleepStage.REM // late REM -> kept

        val result = classifier.postProcessStages(
            epochsFrom(stages),
            onsetMillis = baseMs + 10 * EPOCH_DURATION_MS
        )

        assertThat(result[1].stage).isEqualTo(SleepStage.LIGHT)
        assertThat(result.subList(20, 26).all { it.stage == SleepStage.LIGHT }).isTrue()
        assertThat(result.subList(130, 137).all { it.stage == SleepStage.REM }).isTrue()
    }

    @Test
    fun mergesShortRemAndDemotesShortDeepFragments() {
        val stages = MutableList(180) { SleepStage.LIGHT }
        // 2-epoch (1 min) REM burst at index 140 -> LIGHT
        stages[140] = SleepStage.REM
        stages[141] = SleepStage.REM
        // 10-epoch (5 min) DEEP fragment at index 40 -> LIGHT
        for (i in 40 until 50) stages[i] = SleepStage.DEEP
        // 34-epoch (17 min) DEEP run at index 70 -> kept
        for (i in 70 until 104) stages[i] = SleepStage.DEEP

        val result = classifier.postProcessStages(
            epochsFrom(stages),
            onsetMillis = baseMs
        )

        assertThat(result.subList(140, 142).all { it.stage == SleepStage.LIGHT }).isTrue()
        assertThat(result.subList(40, 50).all { it.stage == SleepStage.LIGHT }).isTrue()
        assertThat(result.subList(70, 104).all { it.stage == SleepStage.DEEP }).isTrue()
    }

    @Test
    fun filtersSingleEpochAwakeAndBridgesShortGapBetweenSustainedAwake() {
        val stages = MutableList(40) { SleepStage.LIGHT }
        // Single isolated AWAKE epoch -> LIGHT
        stages[10] = SleepStage.AWAKE
        // Sustained AWAKE, 3-epoch gap (<5 min), sustained AWAKE -> bridged to AWAKE
        stages[20] = SleepStage.AWAKE
        stages[21] = SleepStage.AWAKE
        stages[25] = SleepStage.AWAKE
        stages[26] = SleepStage.AWAKE

        val result = classifier.postProcessStages(
            epochsFrom(stages),
            onsetMillis = baseMs
        )

        assertThat(result[10].stage).isEqualTo(SleepStage.LIGHT)
        assertThat(result.subList(20, 27).all { it.stage == SleepStage.AWAKE }).isTrue()
    }
}
