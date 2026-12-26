package dev.vic41148.somn.core.ui.components

import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HypnogramRunsTest {

    @Test
    fun `trailing single awake epoch gets no visible row and no total`() {
        val stages = listOf(SleepStage.LIGHT, SleepStage.LIGHT, SleepStage.LIGHT, SleepStage.LIGHT, SleepStage.AWAKE)
        val runs = buildStageRuns(stages)

        assertEquals(
            listOf(SleepStage.LIGHT to 4),
            visibleStageRuns(runs, epochSeconds = 30)
        )
        assertFalse(stageRunTotalsMinutes(runs, epochSeconds = 30).containsKey(SleepStage.AWAKE))
        assertEquals(2, stageRunTotalsMinutes(runs, epochSeconds = 30)[SleepStage.LIGHT])
    }

    @Test
    fun `sub-minute runs stay in totals when the stage total reaches one minute`() {
        // Two separate 30 s AWAKE runs: each rounds to 0 minutes on its own, but the
        // stage total is 1 minute, so the total must keep AWAKE while rows hide both runs.
        val stages = listOf(
            SleepStage.AWAKE,
            SleepStage.LIGHT, SleepStage.LIGHT,
            SleepStage.AWAKE
        )
        val runs = buildStageRuns(stages)

        assertEquals(
            listOf(SleepStage.LIGHT to 2),
            visibleStageRuns(runs, epochSeconds = 30)
        )
        assertEquals(1, stageRunTotalsMinutes(runs, epochSeconds = 30)[SleepStage.AWAKE])
    }

    @Test
    fun `single epoch run is visible when an epoch lasts one minute`() {
        val runs = buildStageRuns(listOf(SleepStage.DEEP))

        assertEquals(listOf(SleepStage.DEEP to 1), visibleStageRuns(runs, epochSeconds = 60))
        assertEquals(1, stageRunTotalsMinutes(runs, epochSeconds = 60)[SleepStage.DEEP])
    }

    @Test
    fun `all sub-minute runs leave no visible rows and no totals`() {
        val runs = buildStageRuns(listOf(SleepStage.REM))

        assertTrue(visibleStageRuns(runs, epochSeconds = 30).isEmpty())
        assertTrue(stageRunTotalsMinutes(runs, epochSeconds = 30).isEmpty())
    }
}
