package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.DebtLevel
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.RecoveryPlan
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepDebtUseCaseTest {

    private val useCase = SleepDebtUseCase()
    private val zone: ZoneId = java.time.ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 15)

    private fun sessionOnDate(date: LocalDate, durationMinutes: Int) = SleepSession(
        startTimeMillis = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        sleepDurationMinutes = durationMinutes,
        isCompleted = true
    )

    /** Builds all 14 sessions in the rolling window, keyed by "days ago" (0 = today). */
    private fun buildWindow(durationForDaysAgo: (Int) -> Int): List<SleepSession> =
        (0..13).map { daysAgo -> sessionOnDate(today.minusDays(daysAgo.toLong()), durationForDaysAgo(daysAgo)) }

    @Test
    fun calculate_noSessions_reportsNoDebtAndNoRecoveryPlan() {
        val (debt, plan) = useCase.calculate(emptyList(), targetSleepMinutes = 480, zone = zone, today = today)
        assertThat(debt.totalDebtMinutes).isEqualTo(0)
        assertThat(debt.level).isEqualTo(DebtLevel.NONE)
        assertThat(debt.trend).isEqualTo(DebtTrend.INSUFFICIENT_DATA)
        assertThat(plan).isEqualTo(RecoveryPlan.NONE)
    }

    @Test
    fun calculate_consistentShortfall_accumulatesDebtAndBuildsRecoveryPlan() {
        // 60min shortfall every night for 14 nights, decay-weighted (4-day half-life):
        // 60 * sum(0.5^(d/4) for d in 0..13) = 343.8 -> 344min weighted debt.
        val sessions = buildWindow { 420 }
        val (debt, plan) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)

        assertThat(debt.totalDebtMinutes).isEqualTo(344)
        assertThat(debt.level).isEqualTo(DebtLevel.SEVERE)
        assertThat(debt.trend).isEqualTo(DebtTrend.STABLE)

        // F-7: debt split exactly - ceil(344/90) = 4 nights at 86m = 344m, no overshoot.
        assertThat(plan.additionalMinutesPerNight).isEqualTo(86)
        assertThat(plan.estimatedRecoveryDays).isEqualTo(4)
        assertThat(plan.suggestedBedtimeShiftMinutes).isEqualTo(86)
        assertThat(plan.additionalMinutesPerNight * plan.estimatedRecoveryDays).isEqualTo(344)
    }

    @Test
    fun calculate_incompleteSessionsAreExcludedFromDebtCalculation() {
        val incompleteSession = SleepSession(
            startTimeMillis = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
            sleepDurationMinutes = 100,
            isCompleted = false
        )
        val (debt, _) = useCase.calculate(listOf(incompleteSession), targetSleepMinutes = 480, zone = zone, today = today)
        // Excluded session means that day has no data, contributes 0, not a huge debt spike.
        assertThat(debt.totalDebtMinutes).isEqualTo(0)
    }

    @Test
    fun calculate_massiveSurplusOnASingleNight_isCappedAtNinetyMinutes() {
        // One night of major oversleep (target 480, actual 800 => -320min raw) should only
        // offset the total by the 90min cap, not the full 320min surplus.
        val surplusSession = sessionOnDate(today, durationMinutes = 800)
        val (debt, plan) = useCase.calculate(listOf(surplusSession), targetSleepMinutes = 480, zone = zone, today = today)

        assertThat(debt.totalDebtMinutes).isEqualTo(0) // -90 raw, coerced to 0 at the floor
        assertThat(debt.level).isEqualTo(DebtLevel.NONE)
        assertThat(plan).isEqualTo(RecoveryPlan.NONE)
    }

    @Test
    fun calculate_recentWeekWorseThanPriorWeek_trendIsWorsening() {
        // Prior 7 nights (days 13..7 ago) on target, recent 7 nights (days 6..0 ago) 60min short.
        val sessions = buildWindow { daysAgo -> if (daysAgo <= 6) 420 else 480 }
        val (debt, _) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)
        assertThat(debt.trend).isEqualTo(DebtTrend.WORSENING)
    }

    @Test
    fun calculate_recentWeekBetterThanPriorWeek_trendIsImproving() {
        // Prior 7 nights 60min short, recent 7 nights on target.
        val sessions = buildWindow { daysAgo -> if (daysAgo <= 6) 480 else 420 }
        val (debt, _) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)
        assertThat(debt.trend).isEqualTo(DebtTrend.IMPROVING)
    }

    @Test
    fun calculate_smallWeekOverWeekDifference_trendStaysStable() {
        // Only a 5min swing between weeks, within the +/-10min STABLE band.
        val sessions = buildWindow { daysAgo -> if (daysAgo <= 6) 475 else 480 }
        val (debt, _) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)
        assertThat(debt.trend).isEqualTo(DebtTrend.STABLE)
    }

    @Test
    fun calculate_doesNotDropSessionWhenTwoStartOnSameCalendarDay() {
        // F-17: sleeping 00:15-06:15 on day D-1 and 23:30-07:30 ending on day D both started on
        // D-1's calendar date, so start-date bucketing dropped one night.
        val zone = this.zone
        val yesterday = today.minusDays(1)
        val night1Start = yesterday.atTime(0, 15).atZone(zone).toInstant().toEpochMilli()
        val night1End = yesterday.atTime(6, 15).atZone(zone).toInstant().toEpochMilli()
        val night2Start = yesterday.atTime(23, 30).atZone(zone).toInstant().toEpochMilli()
        val night2End = today.atTime(7, 30).atZone(zone).toInstant().toEpochMilli()

        val sessions = listOf(
            SleepSession(startTimeMillis = night2Start, endTimeMillis = night2End, sleepDurationMinutes = 480, isCompleted = true),
            SleepSession(startTimeMillis = night1Start, endTimeMillis = night1End, sleepDurationMinutes = 360, isCompleted = true)
        )
        val (debt, _) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)

        assertThat(debt.dailyBreakdown.count { it.hasData }).isEqualTo(2)
        // Exact target night (night 2) has 0 debt -> not marked as a deficit.
        val todayRow = debt.dailyBreakdown.first { it.date == today }
        assertThat(todayRow.hasDeficit).isFalse()
        // Yesterday's 120min deficit decay-weights (1 day, 4-day half-life) to 101min.
        assertThat(debt.totalDebtMinutes).isEqualTo(101)
    }

    @Test
    fun calculate_recentDeficitOutweighsSameDeficitThirteenDaysAgo() {
        val recent = useCase.calculate(
            listOf(sessionOnDate(today, durationMinutes = 420)), targetSleepMinutes = 480, zone = zone, today = today
        ).first
        val older = useCase.calculate(
            listOf(sessionOnDate(today.minusDays(13), durationMinutes = 420)), targetSleepMinutes = 480, zone = zone, today = today
        ).first

        assertThat(recent.totalDebtMinutes).isEqualTo(60)
        assertThat(older.totalDebtMinutes).isEqualTo(6)
        assertThat(recent.totalDebtMinutes).isGreaterThan(older.totalDebtMinutes)
    }

    @Test
    fun calculate_surplusCapAppliesBeforeDecayWeighting() {
        // Today oversleeps by 320min, capped to a 90min surplus credit at weight 1.
        // Yesterday is 200min short, weighted to about 168min. Net weighted debt 78,
        // where the old flat sum after capping would have been 110.
        val sessions = listOf(
            sessionOnDate(today, durationMinutes = 800),
            sessionOnDate(today.minusDays(1), durationMinutes = 280)
        )
        val (debt, _) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)

        assertThat(debt.totalDebtMinutes).isEqualTo(78)
    }

    @Test
    fun calculate_eightyMinuteDebtPlanDoesNotOvershoot() {
        // F-7 regression: an 80m debt prescribed 75m x 2 = 150m. The plan must
        // total exactly the debt, and one night asserts no trend.
        val (debt, plan) = useCase.calculate(
            listOf(sessionOnDate(today, durationMinutes = 400)), targetSleepMinutes = 480, zone = zone, today = today
        )

        assertThat(debt.totalDebtMinutes).isEqualTo(80)
        assertThat(debt.trend).isEqualTo(DebtTrend.INSUFFICIENT_DATA)
        assertThat(plan.additionalMinutesPerNight * plan.estimatedRecoveryDays).isEqualTo(80)
        assertThat(plan.explanation).doesNotContain("150")
    }

    @Test
    fun calculate_finalNightTakesOnlyTheRemainder() {
        // 91m debt at the 90m cap: 46m + 45m, explained honestly.
        val (debt, plan) = useCase.calculate(
            listOf(sessionOnDate(today, durationMinutes = 389)), targetSleepMinutes = 480, zone = zone, today = today
        )

        assertThat(debt.totalDebtMinutes).isEqualTo(91)
        assertThat(plan.estimatedRecoveryDays).isEqualTo(2)
        assertThat(plan.additionalMinutesPerNight).isEqualTo(46)
        assertThat(plan.explanation).contains("final night needs only 45m")
    }

    @Test
    fun calculate_recoveryExplanationNamesTheRecencyWeightingInBothLanguages() {
        val sessions = buildWindow { 420 }
        val (_, plan) = useCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)

        assertThat(plan.explanation).contains("weighted toward recent nights")
        assertThat(plan.russianExplanation).contains("недавние ночи весят больше")
    }
}
