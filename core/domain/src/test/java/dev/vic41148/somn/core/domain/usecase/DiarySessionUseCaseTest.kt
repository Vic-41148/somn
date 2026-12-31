package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.8 (#40, D13): diary nights are user-tapped blocks with a morning form.
 * Duration counts toward debt and readiness; stage/audio/sensor baselines
 * must never see a diary night (it has no epochs and no mic audio).
 */
class DiarySessionUseCaseTest {

    private val useCase = DiarySessionUseCase()

    // 2026-01-05 23:00 UTC -> 2026-01-06 07:00 UTC.
    private val startMillis = 1_767_841_200_000L
    private val stopMillis = startMillis + 8 * 60 * 60 * 1000L

    private fun build(
        latency: Int = 15,
        awakenings: Int = 2,
        waso: Int = 20,
        quality: Int = 4,
        stop: Long = stopMillis
    ) = useCase.build(
        startMillis = startMillis,
        stopMillis = stop,
        latencyMinutes = latency,
        awakenings = awakenings,
        wasoMinutes = waso,
        subjectiveQuality = quality,
        targetMinutes = 480,
        timezoneId = "UTC"
    )

    @Test
    fun buildsDiarySessionWithFormAdjustedDuration() {
        val session = build()

        assertNotNull(session)
        // 480 in bed - 15 latency - 20 WASO = 445 asleep.
        assertEquals(445, session!!.sleepDurationMinutes)
        assertEquals(480, session.timeInBedMinutes)
        assertEquals(SessionType.DIARY, session.sessionType)
        assertTrue(session.isCompleted)
        assertEquals(false, session.alarmUsed)
        assertEquals(15, session.sleepOnsetMinutes)
        assertEquals(2, session.wakeEvents)
        assertEquals(4, session.moodRating)
        assertEquals(startMillis + 15 * 60_000L, session.startTimeMillis)
        assertEquals(stopMillis, session.endTimeMillis)
        assertEquals("", session.notes)
    }

    @Test
    fun rejectsStopAtOrBeforeStart() {
        assertNull(build(stop = startMillis))
        assertNull(build(stop = startMillis - 1))
    }

    @Test
    fun rejectsWhenLatencyAndWasoConsumeTheBlock() {
        assertNull(build(latency = 400, waso = 200))
    }

    @Test
    fun rejectsOutOfRangeQuality() {
        assertNull(build(quality = 0))
        assertNull(build(quality = 6))
    }

    private fun buildValidated(
        latency: Int = 15,
        waso: Int = 20,
        quality: Int = 4,
        stop: Long = stopMillis,
        start: Long = startMillis,
        oversleepThresholdMinutes: Int = 120
    ) = useCase.buildValidated(
        startMillis = start,
        stopMillis = stop,
        latencyMinutes = latency,
        awakenings = 2,
        wasoMinutes = waso,
        subjectiveQuality = quality,
        targetMinutes = 480,
        timezoneId = "UTC",
        oversleepThresholdMinutes = oversleepThresholdMinutes
    )

    private fun validationError(result: DiaryBuildResult): DiaryValidationError =
        (result as DiaryBuildResult.Failure).error

    @Test
    fun blockUnderFifteenMinutesIsTooShort() {
        assertEquals(
            DiaryValidationError.TOO_SHORT,
            validationError(buildValidated(stop = startMillis + 10 * 60_000L))
        )
        assertNull(build(stop = startMillis + 10 * 60_000L))
    }

    @Test
    fun sleepUnderFifteenMinutesAfterFormIsTooShort() {
        // 60m in bed - 50 latency - 3 WASO = 7m asleep: an accidental tap, not a night.
        assertEquals(
            DiaryValidationError.TOO_SHORT,
            validationError(
                buildValidated(latency = 50, waso = 3, stop = startMillis + 60 * 60_000L)
            )
        )
    }

    @Test
    fun blockOverTwentyFourHoursIsTooLong() {
        assertEquals(
            DiaryValidationError.TOO_LONG,
            validationError(buildValidated(stop = startMillis + 25 * 60 * 60 * 1000L))
        )
        assertNull(build(stop = startMillis + 25 * 60 * 60 * 1000L))
    }

    @Test
    fun stopAtOrBeforeStartIsStopBeforeStart() {
        assertEquals(
            DiaryValidationError.STOP_BEFORE_START,
            validationError(buildValidated(stop = startMillis))
        )
        assertEquals(
            DiaryValidationError.STOP_BEFORE_START,
            validationError(buildValidated(stop = startMillis - 3_600_000L))
        )
    }

    @Test
    fun latencyAndWasoConsumingBlockIsTyped() {
        assertEquals(
            DiaryValidationError.LATENCY_WASO_EXCEEDS_BLOCK,
            validationError(buildValidated(latency = 400, waso = 200))
        )
    }

    @Test
    fun outOfRangeQualityIsInvalidQuality() {
        assertEquals(
            DiaryValidationError.INVALID_QUALITY,
            validationError(buildValidated(quality = 0))
        )
        assertEquals(
            DiaryValidationError.INVALID_QUALITY,
            validationError(buildValidated(quality = 6))
        )
    }

    @Test
    fun oversleepUsesUserThresholdLikePrimaryNights() {
        // 600m asleep vs 480m target + 60m threshold: oversleep. 480m asleep: not.
        val overslept = (buildValidated(
            latency = 0,
            waso = 0,
            quality = 4,
            stop = startMillis + 10 * 60 * 60 * 1000L,
            oversleepThresholdMinutes = 60
        ) as DiaryBuildResult.Success).session
        assertEquals(true, overslept.isOversleep)

        val normal = (buildValidated(
            latency = 0,
            waso = 0,
            quality = 4,
            oversleepThresholdMinutes = 60
        ) as DiaryBuildResult.Success).session
        assertEquals(false, normal.isOversleep)
    }

    @Test
    fun scoreIsDurationBasedAndBounded() {
        val fullNight = build(latency = 0, waso = 0, quality = 5)!!
        val shortNight = build(latency = 0, waso = 0, quality = 5, stop = startMillis + 3 * 60 * 60 * 1000L)!!

        assertTrue(fullNight.sleepScore in 0..100)
        assertTrue(shortNight.sleepScore in 0..100)
        assertTrue(
            "full ${fullNight.sleepScore} must beat short ${shortNight.sleepScore}",
            fullNight.sleepScore > shortNight.sleepScore
        )
    }

    // ---- D13: duration counts, baselines exclude ----

    private fun trackedNight(
        startMillisValue: Long,
        durationMinutes: Int,
        deepPercent: Float = 20f,
        score: Int = 80
    ): SleepSession = SleepSession(
        startTimeMillis = startMillisValue,
        endTimeMillis = startMillisValue + durationMinutes * 60_000L,
        sleepDurationMinutes = durationMinutes,
        sleepEfficiency = 90f,
        deepSleepPercent = deepPercent,
        lightSleepPercent = 50f,
        remSleepPercent = 25f,
        sleepScore = score,
        isCompleted = true,
        sessionType = SessionType.MAIN_SLEEP
    )

    @Test
    fun summarizeCountsDiaryDurationButNotItsStagesOrScore() {
        val tracked = trackedNight(startMillis, 480, deepPercent = 24f, score = 90)
        // Next wake day: summarizeSessions dedupes to one representative per
        // wake day, so the diary night must not share the tracked night's day.
        val diary = build()!!.copy(
            startTimeMillis = startMillis + 15 * 60_000L + 86_400_000L,
            endTimeMillis = stopMillis + 86_400_000L,
            deepSleepPercent = 0f,
            sleepScore = 40
        )

        val summary = summarizeSessions(listOf(tracked, diary))!!

        assertEquals(2, summary.nights)
        assertEquals(480 + 445, summary.totalSleepMinutes)
        // Stage/score averages stay over tracked nights only.
        assertEquals(24, summary.avgDeepPercent)
        assertEquals(90, summary.avgScore)
        assertEquals(90, summary.bestScore)
    }

    @Test
    fun unknownStageNightCountsDurationButNotStageBaselines() {
        // F-1: a flat-signal night reports 0/0/0 stages. Its duration still
        // counts, but its zero percentages must not drag stage baselines down.
        val tracked = trackedNight(startMillis, 480, deepPercent = 24f, score = 90)
        val unknownNight = trackedNight(
            startMillis + 24 * 60 * 60 * 1000L, 390, deepPercent = 0f, score = 78
        ).copy(lightSleepPercent = 0f, remSleepPercent = 0f)

        // Still a sensor night for score/timing, but not a stage baseline.
        assertEquals(true, unknownNight.countsTowardStageBaselines())
        assertEquals(false, unknownNight.hasEstimatedStages())

        val summary = summarizeSessions(listOf(tracked, unknownNight))!!

        assertEquals(2, summary.nights)
        assertEquals(480 + 390, summary.totalSleepMinutes)
        // Deep average stays over the tracked night only; score keeps both.
        assertEquals(24, summary.avgDeepPercent)
        assertEquals(84, summary.avgScore)
    }

    @Test
    fun diaryOnlyHistoryHasZeroStageAndScoreAveragesNotZerosFromDiary() {
        val summary = summarizeSessions(listOf(build()!!))!!

        assertEquals(1, summary.nights)
        assertEquals(445, summary.totalSleepMinutes)
        assertEquals(0, summary.avgDeepPercent)
        assertEquals(0, summary.avgScore)
    }

    @Test
    fun diaryEfficiencyExcludedFromSensorBaselineAndScoredFlagTracksSurvivors() {
        val tracked = trackedNight(startMillis, 480, deepPercent = 24f, score = 90)
        // Separate wake day from the tracked night (see dedup note above).
        val diary = build()!!.copy(
            startTimeMillis = startMillis + 15 * 60_000L + 86_400_000L,
            endTimeMillis = stopMillis + 86_400_000L
        )

        val mixed = summarizeSessions(listOf(tracked, diary))!!
        // Tracked efficiency is 90; the diary's self-reported ~92.7 must not move it.
        assertEquals(90, mixed.avgEfficiencyPercent)
        assertEquals(true, mixed.hasScoredSessions)
        assertEquals(true, mixed.hasEstimatedEfficiency)

        val diaryOnly = summarizeSessions(listOf(diary))!!
        assertEquals(false, diaryOnly.hasScoredSessions)
        assertEquals(false, diaryOnly.hasEstimatedEfficiency)
        assertEquals(0, diaryOnly.avgEfficiencyPercent)
        // Duration and night counts still include the diary night.
        assertEquals(1, diaryOnly.nights)
        assertEquals(445, diaryOnly.totalSleepMinutes)
    }

    @Test
    fun clinicianPdfLabelsDiaryScoreAndEfficiencyAsSelfReported() {
        val model = toClinicianPdfModel(listOf(build()!!))

        val summaryRows = model.sections.first { it.heading == "Summary" }.rows.toMap()
        assertEquals("Not estimated", summaryRows["Average score"])

        val nightly = model.sections.first { it.heading == "30-night summary" }.rows.single()
        assertTrue(nightly.second, nightly.second.contains("Not estimated"))
        assertTrue(
            nightly.second,
            nightly.second.contains("diary score (self-reported)")
        )
    }

    @Test
    fun shortDiaryNightCountsTowardSleepDebt() {
        // SleepDebtUseCase windows on today, so the diary block is relative to now.
        val now = System.currentTimeMillis()
        val diaryStart = now - 5 * 60 * 60 * 1000L
        val diary = useCase.build(
            startMillis = diaryStart,
            stopMillis = now,
            latencyMinutes = 0,
            awakenings = 0,
            wasoMinutes = 0,
            subjectiveQuality = 3,
            targetMinutes = 480,
            timezoneId = "UTC"
        )!!

        val (debt, _) = SleepDebtUseCase().calculate(listOf(diary), targetSleepMinutes = 480)

        assertTrue("5h diary night vs 8h target must register debt: $debt", debt.totalDebtMinutes > 0)
    }

    @Test
    fun diaryNightCountsTowardReadinessNightsUsed() {
        val diary = build()!!.copy(sleepScore = 70)
        val noDebt = dev.vic41148.somn.core.domain.model.SleepDebt(
            totalDebtMinutes = 0,
            trend = dev.vic41148.somn.core.domain.model.DebtTrend.INSUFFICIENT_DATA,
            level = dev.vic41148.somn.core.domain.model.DebtLevel.NONE,
            dailyBreakdown = emptyList()
        )

        val result = assessReadiness(
            sessions = listOf(diary),
            debt = noDebt,
            nowMillis = stopMillis
        )

        assertNotNull(result)
        assertEquals(1, result!!.nightsUsed)
    }

    @Test
    fun zeroDurationRowsAreNeverPrimaryNightsOrBaselineContributors() {
        // Accidental start/stop taps saved by older builds completed as 0m
        // rows. They must not count as nights anywhere (streaks, debt,
        // readiness, chronotype/stage baselines).
        val zero = trackedNight(startMillis, 0)

        assertEquals(false, zero.countsAsPrimaryNight())
        assertEquals(false, zero.countsTowardStageBaselines())
        assertEquals(0, weeklyRhythm(listOf(zero), java.time.ZoneId.of("UTC"), zero.wakeDay(java.time.ZoneId.of("UTC")), 7).count { it.second != null })
    }

    @Test
    fun diaryNightCountsTowardWeeklyRhythmStreak() {
        val diary = build()!!
        val wakeDate = diary.wakeDay(java.time.ZoneId.of("UTC"))
        val rhythm = weeklyRhythm(
            sessions = listOf(diary),
            zone = java.time.ZoneId.of("UTC"),
            today = wakeDate,
            days = 7
        )

        assertNotNull(rhythm.last().second)
        assertEquals(SessionType.DIARY, rhythm.last().second!!.sessionType)
    }
}
