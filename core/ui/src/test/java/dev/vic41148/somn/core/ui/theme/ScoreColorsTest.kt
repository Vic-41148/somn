package dev.vic41148.somn.core.ui.theme

import dev.vic41148.somn.core.domain.usecase.ReadinessZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ScoreColorsTest {

    @Test
    fun `tier boundaries land on the documented thresholds`() {
        assertEquals(ScoreTier.GREAT, ScoreTier.of(100))
        assertEquals(ScoreTier.GREAT, ScoreTier.of(80))
        assertEquals(ScoreTier.GOOD, ScoreTier.of(79))
        assertEquals(ScoreTier.GOOD, ScoreTier.of(60))
        assertEquals(ScoreTier.FAIR, ScoreTier.of(59))
        assertEquals(ScoreTier.FAIR, ScoreTier.of(40))
        assertEquals(ScoreTier.POOR, ScoreTier.of(39))
        assertEquals(ScoreTier.POOR, ScoreTier.of(0))
    }

    @Test
    fun `scoreColor uses the shared ramp`() {
        assertEquals(ScoreGreat, scoreColor(80))
        assertEquals(ScoreGood, scoreColor(60))
        assertEquals(ScoreFair, scoreColor(40))
        assertEquals(ScorePoor, scoreColor(0))
    }

    @Test
    fun `labels match the unified non-judgmental tier wording shown to users`() {
        assertEquals("Great", ScoreTier.of(85).label)
        assertEquals("Good", ScoreTier.of(60).label)
        assertEquals("Fair", ScoreTier.of(40).label)
        assertEquals("Recovering", ScoreTier.of(0).label)
        assertEquals("Recovering", ScoreTier.of(39).label)
        assertEquals("Fair", ScoreTier.of(59).label)
        assertEquals("Good", ScoreTier.of(79).label)
        assertEquals("Great", ScoreTier.of(100).label)
    }

    @Test
    fun `readinessColor maps ReadinessZone thresholds directly without sleep score ramp`() {
        assertEquals(ScoreGreat, readinessColor(ReadinessZone.READY))
        assertEquals(ScoreFair, readinessColor(ReadinessZone.STEADY))
        assertEquals(ScorePoor, readinessColor(ReadinessZone.REST))
    }
}