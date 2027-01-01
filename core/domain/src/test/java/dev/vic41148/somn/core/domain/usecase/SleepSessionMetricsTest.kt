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
    fun unknownEpochsCountAsSleepForDurationButNotStagePercents() {
        // F-1 trap: UNKNOWN = asleep, stage not estimable. A 6.5h UNKNOWN night
        // must keep its real duration, not collapse to 0m or be discarded.
        val epochs = List(780) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * EPOCH_DURATION_MS,
                stage = SleepStage.UNKNOWN,
                movementMagnitude = 0.0018f,
                movementVariability = 0.0013f
            )
        }
        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = epochs,
            endTimeMillis = startMs + 390 * 60_000L
        )

        assertEquals(390, result.timeInBedMinutes)
        assertEquals(390, result.sleepDurationMinutes)
        assertEquals(100f, result.sleepEfficiency, 0.1f)
        assertEquals(0f, result.deepSleepPercent, 0.01f)
        assertEquals(0f, result.lightSleepPercent, 0.01f)
        assertEquals(0f, result.remSleepPercent, 0.01f)
    }

    @Test
    fun burstAndDuplicateTimestampsNeverLetDurationExceedTimeInBed() {
        // F-2/F-9 shape: 800 epochs squeezed into a 394-minute span (burst at
        // the start plus one exact duplicate timestamp). Epoch-count math gave
        // 400m > 394m in bed; timestamp-span math must stay <= 394m.
        val stepMs = 394L * 60_000L / 800
        val epochs = List(800) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * stepMs,
                stage = SleepStage.UNKNOWN,
                movementMagnitude = 0.0018f,
                movementVariability = 0.0013f
            )
        }.toMutableList()
        // Duplicate an existing timestamp (the audited night had exactly one).
        epochs.add(100, epochs[100].copy())

        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = epochs,
            endTimeMillis = startMs + 394 * 60_000L
        )

        assertEquals(394, result.timeInBedMinutes)
        assertTrue(
            "sleep ${result.sleepDurationMinutes}m must not exceed in-bed 394m",
            result.sleepDurationMinutes <= 394
        )
        assertTrue(result.sleepDurationMinutes >= 390)
        assertTrue(result.sleepEfficiency <= 100f)
        assertTrue(result.sleepEfficiency > 98f)
    }

    @Test
    fun timestampDerivedDurationForRestoredPreFixNightStaysWithinSpan() {
        // Display-path helper: a restored night stored with epoch-count math
        // (800 epochs, 400m claimed) recomputes inside its 394m span.
        val stepMs = 394L * 60_000L / 800
        val epochs = List(800) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * stepMs,
                stage = SleepStage.LIGHT,
                movementMagnitude = 0.0018f,
                movementVariability = 0.0013f
            )
        }

        val minutes = timestampDerivedSleepDurationMinutes(
            epochs, startMs, startMs + 394 * 60_000L
        )

        assertTrue(minutes <= 394)
        assertTrue(minutes >= 390)
    }

    @Test
    fun stagePercentsAreComputedOverKnownEpochsOnly() {
        // 10 UNKNOWN + 6 LIGHT + 2 DEEP + 2 REM: known-only denominator (10)
        // gives 60/20/20, not the old sleep-denominator 30/10/10.
        val stages = List(10) { SleepStage.UNKNOWN } + List(6) { SleepStage.LIGHT } +
            List(2) { SleepStage.DEEP } + List(2) { SleepStage.REM }
        val epochs = stages.mapIndexed { i, stage ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * EPOCH_DURATION_MS,
                stage = stage,
                movementMagnitude = 0.02f,
                movementVariability = 0.01f
            )
        }

        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = epochs,
            endTimeMillis = startMs + 10 * 60_000L
        )

        assertEquals(10, result.sleepDurationMinutes)
        assertEquals(60f, result.lightSleepPercent, 0.1f)
        assertEquals(20f, result.deepSleepPercent, 0.1f)
        assertEquals(20f, result.remSleepPercent, 0.1f)
    }

    // E1 DST regression: epoch timestamps are instants, so a night crossing a
    // transition must measure elapsed minutes, never naive wall-clock spans.
    // America/New_York springs forward Sun 2026-03-08 (23h day) and
    // Europe/Berlin falls back Sun 2026-10-25 (25h day); zones are explicit so
    // the host timezone cannot skew the expected values.

    private fun dstEpochs(
        startMillis: Long,
        elapsedMinutes: Long,
        awakeEpochs: Int = 0
    ): List<SleepEpoch> {
        val count = (elapsedMinutes * 2).toInt()
        return List(count) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMillis + i * EPOCH_DURATION_MS,
                stage = if (i < awakeEpochs) SleepStage.AWAKE else SleepStage.LIGHT,
                movementMagnitude = 0.02f,
                movementVariability = 0.01f
            )
        }
    }

    @Test
    fun springForwardNightUsesElapsedMinutesNotWallClock() {
        val zone = java.time.ZoneId.of("America/New_York")
        val startMs = java.time.ZonedDateTime.of(2026, 3, 7, 23, 0, 0, 0, zone)
            .toInstant().toEpochMilli()
        val endMs = java.time.ZonedDateTime.of(2026, 3, 8, 7, 0, 0, 0, zone)
            .toInstant().toEpochMilli()
        // 23:00 EST -> 07:00 EDT spans 8 wall hours but 7 elapsed hours.
        assertEquals(420L, (endMs - startMs) / 60_000L)

        val session = SleepSession(
            id = 1L,
            startTimeMillis = startMs,
            endTimeMillis = 0L,
            isCompleted = false
        )
        // First 30 elapsed minutes awake, the remaining 390 minutes asleep.
        val result = summarizeEpochsIntoSession(
            session = session,
            epochs = dstEpochs(startMs, 420, awakeEpochs = 60),
            endTimeMillis = endMs
        )

        assertEquals(420, result.timeInBedMinutes)
        assertEquals(390, result.sleepDurationMinutes)
        assertEquals(30, result.sleepOnsetMinutes)
        assertEquals(92.9f, result.sleepEfficiency, 0.1f)
    }

    @Test
    fun fallBackNightUsesElapsedMinutesNotWallClock() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val startMs = java.time.ZonedDateTime.of(2026, 10, 24, 23, 0, 0, 0, zone)
            .toInstant().toEpochMilli()
        val endMs = java.time.ZonedDateTime.of(2026, 10, 25, 7, 0, 0, 0, zone)
            .toInstant().toEpochMilli()
        // 23:00 CEST -> 07:00 CET spans 8 wall hours but 9 elapsed hours.
        assertEquals(540L, (endMs - startMs) / 60_000L)

        val session = SleepSession(
            id = 1L,
            startTimeMillis = startMs,
            endTimeMillis = 0L,
            isCompleted = false
        )
        val result = summarizeEpochsIntoSession(
            session = session,
            epochs = dstEpochs(startMs, 540),
            endTimeMillis = endMs
        )

        assertEquals(540, result.timeInBedMinutes)
        assertEquals(540, result.sleepDurationMinutes)
        assertEquals(100f, result.sleepEfficiency, 0.1f)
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

    @Test
    fun terminalStopPickupLiftEpochIsExcludedFromWakeEvents() {
        val epochs = listOf(
            SleepEpoch(sessionId = 1L, timestampMillis = startMs, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + EPOCH_DURATION_MS, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 2 * EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 1.66f, movementVariability = 1.0f, vecRms = null, deltaThetaMaxDeg = null, featureVersion = null)
        )
        val result = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = epochs,
            endTimeMillis = startMs + 2 * EPOCH_DURATION_MS + 10_000L
        )
        assertEquals(0, result.wakeEvents)
    }

    @Test
    fun weakTerminalStopPickupLiftStaysAwakeAndIsExcludedFromWakeEvents() {
        val epochs = MutableList(20) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * EPOCH_DURATION_MS,
                stage = SleepStage.LIGHT,
                movementMagnitude = if (i % 2 == 0) 0.01f else 0.04f,
                movementVariability = if (i % 2 == 0) 0.004f else 0.012f,
                vecRms = if (i % 2 == 0) 0.008f else 0.03f,
                featureVersion = 2
            )
        }
        // Weak stop-button pickup lift (< 1.5f) with marker shape.
        epochs[19] = SleepEpoch(
            sessionId = 1L,
            timestampMillis = startMs + 19 * EPOCH_DURATION_MS,
            stage = SleepStage.AWAKE,
            movementMagnitude = 0.35f,
            movementVariability = 1.0f,
            vecRms = null,
            deltaThetaMaxDeg = null,
            featureVersion = null
        )
        val finalized = AdaptiveStageClassifier().finalizeTrackedEpochs(epochs).epochs
        assertEquals(SleepStage.AWAKE, finalized.last().stage)

        val summary = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = finalized,
            endTimeMillis = startMs + 19 * EPOCH_DURATION_MS + 10_000L
        )
        assertEquals(0, summary.wakeEvents)

        // Same weak lift mid-night stays AWAKE and counts as 1 wake event.
        val withMidLift = epochs.toMutableList()
        withMidLift[10] = withMidLift[19].copy(timestampMillis = startMs + 10 * EPOCH_DURATION_MS)
        val finalizedMid = AdaptiveStageClassifier().finalizeTrackedEpochs(withMidLift).epochs
        assertEquals(SleepStage.AWAKE, finalizedMid[10].stage)
        assertEquals(SleepStage.AWAKE, finalizedMid.last().stage)
        val summaryMid = summarizeEpochsIntoSession(
            session = baseSession(),
            epochs = finalizedMid,
            endTimeMillis = startMs + 19 * EPOCH_DURATION_MS + 10_000L
        )
        assertEquals(1, summaryMid.wakeEvents)
    }

    @Test
    fun midNightLiftAndNormalFinalAwakeEpochStillCountAsWakeEvents() {
        val midNightLift = listOf(
            SleepEpoch(sessionId = 1L, timestampMillis = startMs, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 3 * EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 1.66f, movementVariability = 1.0f, vecRms = null, deltaThetaMaxDeg = null, featureVersion = null),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 4 * EPOCH_DURATION_MS, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2)
        )
        assertEquals(
            1,
            summarizeEpochsIntoSession(baseSession(), midNightLift, startMs + 5 * EPOCH_DURATION_MS).wakeEvents
        )

        val normalFinalAwake = listOf(
            SleepEpoch(sessionId = 1L, timestampMillis = startMs, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 3 * EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 0.25f, movementVariability = 0.12f, vecRms = 0.20f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 4 * EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 0.25f, movementVariability = 0.12f, vecRms = 0.20f, featureVersion = 2)
        )
        // Wake run starting > 90 s before stop still counts as 1 wake event.
        assertEquals(
            1,
            summarizeEpochsIntoSession(baseSession(), normalFinalAwake, startMs + 7 * EPOCH_DURATION_MS).wakeEvents
        )
    }

    @Test
    fun edgePlacementAndTrailingPickupAwakeRunsAreExcludedFromWakeEvents() {
        val epochs = listOf(
            SleepEpoch(sessionId = 1L, timestampMillis = startMs, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            // Put-down handling inside initial 60 s placement window.
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 0.22f, movementVariability = 0.10f, vecRms = 0.18f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 2 * EPOCH_DURATION_MS, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 3 * EPOCH_DURATION_MS, stage = SleepStage.LIGHT, movementMagnitude = 0.02f, movementVariability = 0.01f, vecRms = 0.01f, featureVersion = 2),
            // 2-epoch trailing pickup run starting 60 s before stop (regular vector epochs).
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 4 * EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 0.25f, movementVariability = 0.12f, vecRms = 0.20f, featureVersion = 2),
            SleepEpoch(sessionId = 1L, timestampMillis = startMs + 5 * EPOCH_DURATION_MS, stage = SleepStage.AWAKE, movementMagnitude = 0.25f, movementVariability = 0.12f, vecRms = 0.20f, featureVersion = 2)
        )
        assertEquals(
            0,
            summarizeEpochsIntoSession(baseSession(), epochs, startMs + 6 * EPOCH_DURATION_MS).wakeEvents
        )
    }

    @Test
    fun bedtimeVarianceMinutes_handlesFallbackConsistencyMidnightAndFilters() {
        val utc = java.time.ZoneId.of("UTC")
        fun mainAt(dayOffset: Long, hour: Int, minute: Int, id: Long, type: SessionType = SessionType.MAIN_SLEEP, duration: Int = 480) =
            SleepSession(
                id = id,
                startTimeMillis = java.time.ZonedDateTime.of(2026, 12, 10, hour, minute, 0, 0, utc)
                    .plusDays(dayOffset).toInstant().toEpochMilli(),
                endTimeMillis = java.time.ZonedDateTime.of(2026, 12, 10, hour, minute, 0, 0, utc)
                    .plusDays(dayOffset).plusMinutes(duration.toLong()).toInstant().toEpochMilli(),
                sleepDurationMinutes = duration,
                isCompleted = true,
                sessionType = type,
                timezoneId = "UTC"
            )

        // Fewer than 3 primary nights -> null (consistency omitted and renormalized).
        org.junit.Assert.assertNull(bedtimeVarianceMinutes(listOf(mainAt(0, 23, 0, 1L))))
        org.junit.Assert.assertNull(bedtimeVarianceMinutes(listOf(mainAt(0, 23, 0, 1L), mainAt(1, 23, 10, 2L))))

        // Consistent midnight-crossing bedtimes across 3+ nights (23:50, 00:10, 00:00 -> stdev ~ 8.2 min).
        val midnightConsistent = listOf(
            mainAt(0, 23, 50, 1L),
            mainAt(1, 0, 10, 2L),
            mainAt(2, 0, 0, 3L)
        )
        assertEquals(8.2f, bedtimeVarianceMinutes(midnightConsistent)!!, 0.2f)

        // Ignores NAP and zero-duration rows.
        val filtered = listOf(
            mainAt(0, 23, 0, 1L),
            mainAt(1, 23, 0, 2L),
            mainAt(2, 23, 0, 5L),
            mainAt(3, 14, 0, 3L, type = SessionType.NAP),
            mainAt(4, 4, 0, 4L, duration = 0)
        )
        assertEquals(0f, bedtimeVarianceMinutes(filtered)!!, 0.001f)

        // Two primary nights plus a NAP still stays null (< 3 primary nights).
        val twoPlusNap = listOf(
            mainAt(0, 23, 0, 1L),
            mainAt(1, 23, 0, 2L),
            mainAt(2, 14, 0, 3L, type = SessionType.NAP)
        )
        org.junit.Assert.assertNull(bedtimeVarianceMinutes(twoPlusNap))

        // Erratic bedtimes yield high variance.
        val erratic = listOf(mainAt(0, 22, 0, 1L), mainAt(1, 2, 0, 2L), mainAt(2, 5, 0, 3L))
        assertTrue(bedtimeVarianceMinutes(erratic)!! > 100f)
    }
}
