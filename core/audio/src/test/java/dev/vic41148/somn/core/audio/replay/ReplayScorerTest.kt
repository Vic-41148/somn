package dev.vic41148.somn.core.audio.replay

import org.junit.Assert.assertEquals
import org.junit.Test

/** 3.8: golden matching is type-exact within the onset tolerance window. */
class ReplayScorerTest {

    private fun detected(type: String, startMs: Long) =
        DetectedEvent(type = type, startMs = startMs, durationSec = 1, intensityDecibels = 60)

    @Test
    fun matchingTypeWithinToleranceScoresPerfect() {
        val score = scoreEvents(
            expected = listOf(ExpectedEvent("SNORE", startMs = 10_000L, durationSec = 3)),
            detected = listOf(detected("SNORE", 11_500L))
        )

        assertEquals(1, score.matched)
        assertEquals(1.0, score.precision, 0.0)
        assertEquals(1.0, score.recall, 0.0)
    }

    @Test
    fun sameOnsetWrongTypeDoesNotMatch() {
        val score = scoreEvents(
            expected = listOf(ExpectedEvent("SNORE", startMs = 0L, durationSec = 1)),
            detected = listOf(detected("TALK", 0L))
        )

        assertEquals(0, score.matched)
        assertEquals(1, score.falsePositives)
        assertEquals(1, score.missed)
    }

    @Test
    fun onsetOutsideToleranceDoesNotMatch() {
        val score = scoreEvents(
            expected = listOf(ExpectedEvent("COUGH", startMs = 0L, durationSec = 1)),
            detected = listOf(detected("COUGH", 5_000L))
        )

        assertEquals(0, score.matched)
        assertEquals(0.0, score.precision, 0.0)
        assertEquals(0.0, score.recall, 0.0)
    }

    @Test
    fun emptyExpectedAndDetectedIsPerfect() {
        val score = scoreEvents(emptyList(), emptyList())

        assertEquals(1.0, score.precision, 0.0)
        assertEquals(1.0, score.recall, 0.0)
    }
}
