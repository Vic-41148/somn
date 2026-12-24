package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Test

class ExportableSleepStagesTest {

    private val baseMillis = 1_700_000_000_000L

    private fun session(durationSec: Long) = SleepSession(
        startTimeMillis = baseMillis,
        endTimeMillis = baseMillis + durationSec * 1000,
    )

    private fun epoch(atSec: Long, stage: SleepStage = SleepStage.LIGHT) = SleepEpoch(
        sessionId = 1,
        timestampMillis = baseMillis + atSec * 1000,
        stage = stage,
        movementMagnitude = 0f,
    )

    private fun regularEpochs(durationSec: Long, stage: SleepStage = SleepStage.LIGHT): List<SleepEpoch> =
        (0 until durationSec step 30).map { epoch(it, stage) }

    private fun ready(result: ExportableSleepStages): ExportableSleepStages.Ready {
        assertThat(result).isInstanceOf(ExportableSleepStages.Ready::class.java)
        return result as ExportableSleepStages.Ready
    }

    @Test
    fun `still night yields contiguous windows covering the session`() {
        val result = exportableSleepStages(session(600), regularEpochs(600))

        val stages = ready(result).stages
        assertThat(stages).hasSize(20)
        assertThat(stages.first().startMillis).isEqualTo(baseMillis)
        assertThat(stages.last().endMillis).isEqualTo(baseMillis + 600_000)
        for (i in 0 until stages.size - 1) {
            assertThat(stages[i].endMillis).isEqualTo(stages[i + 1].startMillis)
        }
        assertThat(stages.all { it.endMillis > it.startMillis }).isTrue()
    }

    @Test
    fun `lift mid-window clamps the previous window and keeps the awake window`() {
        val epochs = regularEpochs(600) + epoch(155, SleepStage.AWAKE)

        val stages = ready(exportableSleepStages(session(600), epochs)).stages

        val awake = stages.single { it.stage == SleepStage.AWAKE }
        assertThat(awake.startMillis).isEqualTo(baseMillis + 155_000)
        assertThat(awake.endMillis).isEqualTo(baseMillis + 180_000)
        val before = stages[stages.indexOf(awake) - 1]
        assertThat(before.endMillis).isEqualTo(baseMillis + 155_000)
        assertThat(stages.all { it.endMillis > it.startMillis }).isTrue()
    }

    @Test
    fun `lift 8 seconds before wake up keeps an 8 second final window`() {
        val epochs = regularEpochs(600) + epoch(592, SleepStage.AWAKE)

        val stages = ready(exportableSleepStages(session(600), epochs)).stages

        val awake = stages.single { it.stage == SleepStage.AWAKE }
        assertThat(awake.startMillis).isEqualTo(baseMillis + 592_000)
        assertThat(awake.endMillis).isEqualTo(baseMillis + 600_000)
    }

    @Test
    fun `two epochs with equal timestamps keep one window`() {
        val epochs = regularEpochs(600) + epoch(30, SleepStage.DEEP)

        val stages = ready(exportableSleepStages(session(600), epochs)).stages

        val atThirty = stages.filter { it.startMillis == baseMillis + 30_000 }
        assertThat(atThirty).hasSize(1)
        assertThat(atThirty.single().endMillis).isEqualTo(baseMillis + 60_000)
        assertThat(stages.all { it.endMillis > it.startMillis }).isTrue()
    }

    @Test
    fun `epoch before session start never produces a window before start`() {
        val epochs = listOf(epoch(-30)) + regularEpochs(600)

        val stages = ready(exportableSleepStages(session(600), epochs)).stages

        assertThat(stages.first().startMillis).isEqualTo(baseMillis)
        assertThat(stages.all { it.startMillis >= baseMillis }).isTrue()
    }

    @Test
    fun `unsorted input produces the same windows as sorted input`() {
        val epochs = regularEpochs(600)

        val sortedResult = ready(exportableSleepStages(session(600), epochs))
        val shuffledResult = ready(exportableSleepStages(session(600), epochs.reversed()))

        assertThat(shuffledResult.stages).isEqualTo(sortedResult.stages)
    }

    @Test
    fun `session over 24 hours is skipped`() {
        val result = exportableSleepStages(session(26 * 3600), regularEpochs(3600))

        assertThat(result).isInstanceOf(ExportableSleepStages.Skipped::class.java)
        assertThat((result as ExportableSleepStages.Skipped).reason).contains("24")
    }

    @Test
    fun `session under 10 minutes is skipped`() {
        val result = exportableSleepStages(session(120), regularEpochs(120))

        assertThat(result).isInstanceOf(ExportableSleepStages.Skipped::class.java)
        assertThat((result as ExportableSleepStages.Skipped).reason).contains("10")
    }

    @Test
    fun `no valid stages remain is skipped`() {
        val result = exportableSleepStages(session(600), emptyList())

        assertThat(result).isInstanceOf(ExportableSleepStages.Skipped::class.java)
        assertThat((result as ExportableSleepStages.Skipped).reason).contains("no valid")
    }
}
