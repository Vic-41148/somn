package dev.vic41148.somn.feature.tracking

import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.summarizeEpochsIntoSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Accidental start/stop taps must not persist as completed 0-minute nights:
 * they scored ~30 from consistency/wake sub-scores alone and poisoned
 * baselines. The guard discards <2 epochs or <1 minute of actual sleep on
 * every tracking finalization path.
 */
class ShortSessionDiscardTest {

    private val start = 1_767_841_200_000L

    private fun epoch(index: Int, stage: SleepStage = SleepStage.DEEP) = SleepEpoch(
        sessionId = 1L,
        timestampMillis = start + index * 30_000L,
        stage = stage,
        movementMagnitude = 0.01f
    )

    private fun completed(epochs: List<SleepEpoch>): SleepSession =
        summarizeEpochsIntoSession(
            session = SleepSession(startTimeMillis = start),
            epochs = epochs,
            endTimeMillis = start + epochs.size * 30_000L
        )

    @Test
    fun sonarCalibrationTapWithNoEpochsIsDiscarded() {
        val epochs = emptyList<SleepEpoch>()
        assertTrue(isDiscardableShortSession(epochs, completed(epochs)))
    }

    @Test
    fun singleEpochSessionIsDiscarded() {
        val epochs = listOf(epoch(0))
        assertTrue(isDiscardableShortSession(epochs, completed(epochs)))
    }

    @Test
    fun awakeOnlyEpochsYieldZeroSleepAndAreDiscarded() {
        val epochs = listOf(epoch(0, SleepStage.AWAKE), epoch(1, SleepStage.AWAKE), epoch(2, SleepStage.AWAKE))
        val done = completed(epochs)
        assertTrue(done.sleepDurationMinutes < 1)
        assertTrue(isDiscardableShortSession(epochs, done))
    }

    @Test
    fun twoSleepEpochsAreKept() {
        val epochs = listOf(epoch(0), epoch(1))
        assertFalse(isDiscardableShortSession(epochs, completed(epochs)))
    }

    @Test
    fun unknownStageNightIsKeptNotDiscarded() {
        // F-1 trap: UNKNOWN counts as asleep, so a flat-signal night survives
        // completion with its real duration instead of being discarded.
        val epochs = (0 until 780).map { epoch(it, SleepStage.UNKNOWN) }
        val done = completed(epochs)
        assertTrue(done.sleepDurationMinutes >= 380)
        assertFalse(isDiscardableShortSession(epochs, done))
    }

    @Test
    fun normalNightIsKept() {
        val epochs = (0 until 960).map { epoch(it) }
        assertFalse(isDiscardableShortSession(epochs, completed(epochs)))
    }
}
