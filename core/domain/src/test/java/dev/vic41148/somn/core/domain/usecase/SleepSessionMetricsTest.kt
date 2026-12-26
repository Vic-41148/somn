package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.10: unit coverage for [summarizeEpochsIntoSession], shared by live tracking
 * stop, incomplete-night recovery, and session time editing (#144).
 */
class SleepSessionMetricsTest {

    private val startMs = 1_767_841_200_000L

    private fun baseSession(type: SessionType = SessionType.MAIN_SLEEP) = SleepSession(
        id = 1L,
        startTimeMillis = startMs,
        endTimeMillis = 0L,
        isCompleted = false,
        sessionType = type
    )

    private fun epochsOf(vararg stages: SleepStage): List<SleepEpoch> =
        stages.mapIndexed { i, stage ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * EPOCH_DURATION_MS,
                stage = stage,
                movementMagnitude = 0.02f,
                movementVariability = 0.01f
            )
        }

    @Test
    fun computesDurationPercentagesEfficiencyOnsetAndWakeEvents() {
        // 20 epochs = 10 min total:
        // 2 AWAKE (1 min onset), 6 LIGHT, 2 AWAKE (1 wake event), 6 DEEP, 4 REM -> 16 sleep epochs = 8 min.
        val epochs = epochsOf(
            SleepStage.AWAKE, SleepStage.AWAKE,
            SleepStage.LIGHT, SleepStage.LIGHT, SleepStage.LIGHT,
            SleepStage.LIGHT, SleepStage.LIGHT, SleepStage.LIGHT,
            SleepStage.AWAKE, SleepStage.AWAKE,
            SleepStage.DEEP, SleepStage.DEEP, SleepStage.DEEP,
            SleepStage.DEEP, SleepStage.DEEP, SleepStage.DEEP,
            SleepStage.REM, SleepStage.REM, SleepStage.REM, SleepStage.REM
        )
        val endMs = startMs + 10 * 60_000L

        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = epochs,
            endTimeMillis = endMs,
            coughCount = 3,
            avgBrpm = 14.5f
        )

        assertTrue(result.isCompleted)
        assertEquals(10, result.timeInBedMinutes)
        assertEquals(8, result.sleepDurationMinutes)
        assertEquals(80f, result.sleepEfficiency, 0.1f)
        assertEquals(1, result.sleepOnsetMinutes)
        assertEquals(1, result.wakeEvents)
        assertEquals(37.5f, result.deepSleepPercent, 0.1f)
        assertEquals(37.5f, result.lightSleepPercent, 0.1f)
        assertEquals(25.0f, result.remSleepPercent, 0.1f)
        assertEquals(3, result.coughEventCount)
        assertEquals(14.5f, result.avgBrpmOrNull()!!, 0.01f)
        assertFalse(result.isOversleep)
    }

    private fun SleepSession.avgBrpmOrNull(): Float? = avgBreathingRateBrpm

    @Test
    fun emptyEpochsProducesZeroDurationAndEfficiencyWithoutNaN() {
        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = emptyList(),
            endTimeMillis = startMs + 30 * 60_000L
        )

        assertEquals(30, result.timeInBedMinutes)
        assertEquals(0, result.sleepDurationMinutes)
        assertEquals(0f, result.sleepEfficiency, 0.01f)
        assertEquals(0, result.sleepOnsetMinutes)
        assertEquals(0, result.wakeEvents)
        assertEquals(0f, result.deepSleepPercent, 0.01f)
    }

    @Test
    fun oversleepFlagsOnlyMainSleepExceedingTargetPlusThreshold() {
        // 1220 epochs * 30s = 610 min (> 480 + 120 = 600 min).
        val manyLight = List(1220) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * EPOCH_DURATION_MS,
                stage = SleepStage.LIGHT,
                movementMagnitude = 0.04f,
                movementVariability = 0.02f
            )
        }
        val endMs = startMs + 610 * 60_000L

        val main = summarizeEpochsIntoSession(
            session = baseSession(SessionType.MAIN_SLEEP),
            epochs = manyLight,
            endTimeMillis = endMs,
            targetSleepMinutes = 480,
            oversleepThresholdMinutes = 120
        )
        val nap = summarizeEpochsIntoSession(
            session = baseSession(SessionType.NAP),
            epochs = manyLight,
            endTimeMillis = endMs,
            targetSleepMinutes = 480,
            oversleepThresholdMinutes = 120
        )

        assertTrue(main.isOversleep)
        assertFalse(nap.isOversleep)
    }

    @Test
    fun customStartAndEndClampNegativeTimeInBedToZero() {
        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = emptyList(),
            startTimeMillis = startMs + 60_000L,
            endTimeMillis = startMs
        )
        assertEquals(0, result.timeInBedMinutes)
        assertEquals(0f, result.sleepEfficiency, 0.01f)
    }
}
