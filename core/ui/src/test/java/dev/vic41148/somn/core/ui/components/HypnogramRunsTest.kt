package dev.vic41148.somn.core.ui.components

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.ui.R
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
    fun `timestamp run minutes ignore burst epochs`() {
        // F-2 retroactive: 800 epochs in a 394-minute span (11s average cadence)
        // total ~392 minutes by timestamps, not the epoch-count 400 minutes
        // the TalkBack summary used to announce.
        val start = 1_700_000_000_000L
        val stepMs = 394L * 60_000L / 800
        val timestamps = List(800) { start + it * stepMs }
        val stages = List(800) { SleepStage.UNKNOWN }
        val runs = buildStageRuns(stages)

        val minutes = stageRunMinutes(runs, timestamps, start + 394 * 60_000L, epochSeconds = 30)

        assertEquals(1, minutes.size)
        assertTrue("run minutes ${minutes[0]} must be <= 394", minutes[0] <= 394)
        assertTrue("run minutes ${minutes[0]} must be >= 390", minutes[0] >= 390)
        val totals = stageTotalsMinutesFromRunMinutes(runs, minutes)
        assertEquals(minutes[0], totals[SleepStage.UNKNOWN])
    }

    @Test
    fun `timestamp run minutes fall back to epoch counts without timestamps`() {
        val runs = buildStageRuns(listOf(SleepStage.LIGHT, SleepStage.LIGHT, SleepStage.DEEP, SleepStage.DEEP))

        val minutes = stageRunMinutes(runs, emptyList(), null, epochSeconds = 30)

        assertEquals(listOf(1, 1), minutes)
    }

    @Test
    fun `all sub-minute runs leave no visible rows and no totals`() {
        val runs = buildStageRuns(listOf(SleepStage.REM))

        assertTrue(visibleStageRuns(runs, epochSeconds = 30).isEmpty())
        assertTrue(stageRunTotalsMinutes(runs, epochSeconds = 30).isEmpty())
    }

    @Test
    fun `shortLabelRes returns compact single-word stage labels`() {
        assertEquals(R.string.stage_awake, SleepStage.AWAKE.shortLabelRes())
        assertEquals(R.string.stage_short_rem, SleepStage.REM.shortLabelRes())
        assertEquals(R.string.stage_short_light, SleepStage.LIGHT.shortLabelRes())
        assertEquals(R.string.stage_short_deep, SleepStage.DEEP.shortLabelRes())
        assertEquals(R.string.stage_unknown, SleepStage.UNKNOWN.shortLabelRes())
    }

    @Test
    fun `hypnogramAudioLegendCategories groups and orders categories canonically`() {
        fun ev(type: AudioEventType) = AudioEvent(
            id = 1L,
            sessionId = 1L,
            timestampMillis = 1_700_000_000_000L,
            durationSeconds = 2,
            type = type,
            intensityDecibels = 50
        )

        assertEquals(emptyList<HypnogramAudioCategory>(), hypnogramAudioLegendCategories(emptyList()))
        assertEquals(
            listOf(HypnogramAudioCategory.TALK),
            hypnogramAudioLegendCategories(listOf(ev(AudioEventType.TALK)))
        )
        assertEquals(
            listOf(HypnogramAudioCategory.COUGH),
            hypnogramAudioLegendCategories(listOf(ev(AudioEventType.SNEEZE)))
        )
        assertEquals(
            listOf(HypnogramAudioCategory.OTHER),
            hypnogramAudioLegendCategories(listOf(ev(AudioEventType.AMBIENT), ev(AudioEventType.MOVEMENT)))
        )
        assertEquals(
            listOf(
                HypnogramAudioCategory.SNORE,
                HypnogramAudioCategory.TALK,
                HypnogramAudioCategory.COUGH,
                HypnogramAudioCategory.OTHER
            ),
            hypnogramAudioLegendCategories(
                listOf(
                    ev(AudioEventType.AMBIENT),
                    ev(AudioEventType.SNEEZE),
                    ev(AudioEventType.TALK),
                    ev(AudioEventType.SNORE),
                    ev(AudioEventType.COUGH)
                )
            )
        )
    }
}
