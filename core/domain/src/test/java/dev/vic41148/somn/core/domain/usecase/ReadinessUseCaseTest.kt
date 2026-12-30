package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.DebtLevel
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.ExternalVitalsSnapshot
import dev.vic41148.somn.core.domain.model.SleepDebt
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReadinessUseCaseTest {

    private fun sessionOn(
        date: LocalDate,
        hour: Int = 23,
        score: Int = 75,
        durationMinutes: Int = 450
    ) = SleepSession(
        startTimeMillis = date.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        endTimeMillis = date.plusDays(1).atTime(7, 0).atZone(ZoneId.systemDefault()).toInstant()
            .toEpochMilli(),
        sleepDurationMinutes = durationMinutes,
        timeInBedMinutes = durationMinutes + 20,
        sleepEfficiency = 90f,
        sleepScore = score,
        isCompleted = true
    )

    private fun noDebt() = SleepDebt(
        totalDebtMinutes = 0,
        trend = DebtTrend.STABLE,
        level = DebtLevel.NONE,
        dailyBreakdown = emptyList()
    )

    private fun nowMillis(): Long = LocalDate.now().atTime(12, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun `empty sessions return null`() {
        assertThat(assessReadiness(emptyList(), noDebt(), nowMillis = nowMillis())).isNull()
    }

    @Test
    fun `zero duration accidental sessions are excluded from the window`() {
        val today = LocalDate.now()
        val zeroTap = sessionOn(today, score = 30, durationMinutes = 0)

        // A lone 0m row is not a night: nothing to assess.
        assertThat(assessReadiness(listOf(zeroTap), noDebt(), nowMillis = nowMillis())).isNull()

        // Mixed with real nights, the 0m row neither counts nor becomes "last night".
        val real = (1..3).map { sessionOn(today.minusDays(it.toLong()), score = 80) }
        val result = assessReadiness(real + zeroTap, noDebt(), nowMillis = nowMillis())!!
        assertThat(result.nightsUsed).isEqualTo(3)
    }

    @Test
    fun `great week is READY`() {
        val today = LocalDate.now()
        val sessions = (0..6).map { sessionOn(today.minusDays(it.toLong()), score = 85) }
        val result = assessReadiness(sessions, noDebt(), nowMillis = nowMillis())!!
        assertThat(result.zone).isEqualTo(ReadinessZone.READY)
        assertThat(result.isCalibrated).isTrue()
        assertThat(result.nightsUsed).isEqualTo(7)
    }

    @Test
    fun `heavy debt drags verdict to REST`() {
        val today = LocalDate.now()
        val badHours = listOf(21, 1, 23, 2, 0, 22, 3)
        val sessions = badHours.mapIndexed { i, h ->
            sessionOn(today.minusDays(i.toLong()), hour = h, score = 38, durationMinutes = 300)
        }
        val debt = noDebt().copy(totalDebtMinutes = 600, level = DebtLevel.SEVERE)
        val result = assessReadiness(sessions, debt, nowMillis = nowMillis())!!
        assertThat(result.zone).isEqualTo(ReadinessZone.REST)
    }

    @Test
    fun `short last night caps the zone despite perfect vitals`() {
        val today = LocalDate.now()
        val sessions = (1..6).map { sessionOn(today.minusDays(it.toLong()), score = 90) } +
            sessionOn(today, score = 30, durationMinutes = 180)
        val vitals = VitalsDeviation(restingHrDeltaBpm = 0f, hrvDeltaMs = 5f, tempDeltaCelsius = 0f)
        val result = assessReadiness(sessions, noDebt(), vitals, nowMillis = nowMillis())!!
        assertThat(result.zone).isNotEqualTo(ReadinessZone.READY)
    }

    @Test
    fun `missing debt and vitals still score from sleep signals`() {
        val today = LocalDate.now()
        val sessions = (0..4).map { sessionOn(today.minusDays(it.toLong()), score = 80) }
        val result = assessReadiness(sessions, null, null, nowMillis = nowMillis())!!
        assertThat(result.zone).isEqualTo(ReadinessZone.READY)
        assertThat(result.contributors.count { it.hasData }).isEqualTo(2)
    }

    @Test
    fun `scattered bedtimes score lower than steady ones`() {
        val today = LocalDate.now()
        val steady = (0..4).map { sessionOn(today.minusDays(it.toLong()), hour = 23, score = 75) }
        val scatteredHours = listOf(21, 1, 23, 2, 22)
        val scattered = scatteredHours.mapIndexed { i, h ->
            sessionOn(today.minusDays(i.toLong()), hour = h, score = 75)
        }
        val steadyScore = assessReadiness(steady, null, null, nowMillis = nowMillis())!!
            .contributors.first { it.label == "Consistency" }.score
        val scatteredScore = assessReadiness(scattered, null, null, nowMillis = nowMillis())!!
            .contributors.first { it.label == "Consistency" }.score
        assertThat(scatteredScore).isLessThan(steadyScore)
    }

    @Test
    fun `bedtimes across midnight measure as close together`() {
        // 23:30 and 00:30 are 60 min apart, not 23h apart.
        assertThat(circularStdevMinutes(listOf(1410, 30))).isWithin(1f).of(30f)
    }

    @Test
    fun `nap and commute sessions are excluded from readiness window and cap`() {
        val today = LocalDate.now()
        val mainNights = (1..4).map { sessionOn(today.minusDays(it.toLong()), score = 88) }
        val lowNap = sessionOn(today, hour = 14, score = 0, durationMinutes = 30)
            .copy(sessionType = dev.vic41148.somn.core.domain.model.SessionType.NAP)
        val lowCommute = sessionOn(today, hour = 17, score = 20, durationMinutes = 40)
            .copy(sessionType = dev.vic41148.somn.core.domain.model.SessionType.COMMUTE)

        val baseline = assessReadiness(mainNights, noDebt(), nowMillis = nowMillis())!!
        val withShortRest = assessReadiness(mainNights + lowNap + lowCommute, noDebt(), nowMillis = nowMillis())!!

        assertThat(withShortRest.nightsUsed).isEqualTo(baseline.nightsUsed)
        assertThat(withShortRest.score).isEqualTo(baseline.score)
        assertThat(withShortRest.zone).isEqualTo(baseline.zone)
    }

    @Test
    fun `diary night counts toward nightsUsed without score contributor or 45 cap`() {
        val today = LocalDate.now()
        val diary = sessionOn(today, score = 30, durationMinutes = 420)
            .copy(sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY)

        val result = assessReadiness(listOf(diary), noDebt(), nowMillis = nowMillis())!!
        assertThat(result.nightsUsed).isEqualTo(1)
        val lastNight = result.contributors.first { it.label == "Last night" }
        assertThat(lastNight.hasData).isFalse()
        assertThat(lastNight.detail).doesNotContain("Score")
        // Debt score is 100 (zero debt); Diary synthetic score 30 must not cap readiness at 59.
        assertThat(result.score).isEqualTo(100)
    }

    @Test
    fun `zone boundaries match spec`() {
        assertThat(ReadinessZone.from(67)).isEqualTo(ReadinessZone.READY)
        assertThat(ReadinessZone.from(66)).isEqualTo(ReadinessZone.STEADY)
        assertThat(ReadinessZone.from(34)).isEqualTo(ReadinessZone.STEADY)
        assertThat(ReadinessZone.from(33)).isEqualTo(ReadinessZone.REST)
    }

    @Test
    fun `fewer than 3 nights is uncalibrated`() {
        val today = LocalDate.now()
        val sessions = listOf(sessionOn(today, score = 80), sessionOn(today.minusDays(1), score = 80))
        val result = assessReadiness(sessions, null, null, nowMillis = nowMillis())!!
        assertThat(result.isCalibrated).isFalse()
        assertThat(result.contributors.first { it.label == "Consistency" }.hasData).isFalse()
    }

    @Test
    fun `high prior-day activity adds contributor and boosts the verdict`() {
        val today = LocalDate.now()
        val sessions = (0..6).map { sessionOn(today.minusDays(it.toLong()), score = 80) }
        val activity = ActivityDeviation(priorDaySteps = 12_000, priorDayActiveMinutes = 60)
        val without = assessReadiness(sessions, noDebt(), nowMillis = nowMillis())!!
        val with = assessReadiness(sessions, noDebt(), activity = activity, nowMillis = nowMillis())!!
        val contributor = with.contributors.first { it.label == "Yesterday's activity" }
        assertThat(contributor.hasData).isTrue()
        assertThat(contributor.score).isEqualTo(100)
        assertThat(with.score).isGreaterThan(without.score)
    }

    @Test
    fun `missing activity is skipped not scored as quiet`() {
        val today = LocalDate.now()
        val sessions = (0..6).map { sessionOn(today.minusDays(it.toLong()), score = 80) }
        val result = assessReadiness(sessions, noDebt(), nowMillis = nowMillis())!!
        assertThat(result.contributors.none { it.label == "Yesterday's activity" }).isTrue()
    }

    @Test
    fun `zero prior-day steps scores the activity contributor zero`() {
        val today = LocalDate.now()
        val sessions = (0..4).map { sessionOn(today.minusDays(it.toLong()), score = 80) }
        val activity = ActivityDeviation(priorDaySteps = 0, priorDayActiveMinutes = 0)
        val result = assessReadiness(sessions, noDebt(), activity = activity, nowMillis = nowMillis())!!
        assertThat(result.contributors.first { it.label == "Yesterday's activity" }.score).isEqualTo(0)
    }

    @Test
    fun `vitalsDeviation matches the Home median math`() {
        // Home (SleepTrackingViewModel.readinessVitals) compares the last snapshot with
        // the median of the window; the widget must produce the identical deviation.
        val snaps = listOf(
            ExternalVitalsSnapshot(1, restingHeartRateBpm = 50f, avgHeartRateVariabilityMs = 40f, avgSkinTemperatureCelsius = 36.0f),
            ExternalVitalsSnapshot(2, restingHeartRateBpm = 60f, avgHeartRateVariabilityMs = 50f, avgSkinTemperatureCelsius = 36.4f),
            ExternalVitalsSnapshot(3, restingHeartRateBpm = 70f, avgHeartRateVariabilityMs = 60f, avgSkinTemperatureCelsius = 36.8f)
        )
        val deviation = vitalsDeviation(snaps)
        assertThat(deviation.restingHrDeltaBpm).isEqualTo(10f)
        assertThat(deviation.hrvDeltaMs).isEqualTo(10f)
        assertThat(deviation.tempDeltaCelsius).isWithin(0.001f).of(0.4f)
    }

    @Test
    fun `vitalsDeviation with no usable snapshots is empty not zero scored`() {
        assertThat(vitalsDeviation(emptyList()).hasAnyData).isFalse()
        assertThat(
            vitalsDeviation(listOf(ExternalVitalsSnapshot(1))).hasAnyData
        ).isFalse()
    }

    @Test
    fun `real debt and vitals change the verdict the null widget inputs produced`() {
        val today = LocalDate.now()
        val sessions = (0..6).map {
            sessionOn(today.minusDays(it.toLong()), score = 80, durationMinutes = 360)
        }
        val debt = SleepDebtUseCase().calculate(sessions, targetSleepMinutes = 480).first
        assertThat(debt.totalDebtMinutes).isGreaterThan(0)
        val snaps = (1..5).map { id ->
            ExternalVitalsSnapshot(
                id.toLong(),
                restingHeartRateBpm = 55f,
                avgHeartRateVariabilityMs = 45f,
                avgSkinTemperatureCelsius = 36.5f
            )
        } + ExternalVitalsSnapshot(
            6,
            restingHeartRateBpm = 68f,
            avgHeartRateVariabilityMs = 28f,
            avgSkinTemperatureCelsius = 37.2f
        )
        val vitals = vitalsDeviation(snaps)
        val withRealInputs = assessReadiness(sessions, debt, vitals, nowMillis = nowMillis())!!
        val widgetOldInputs = assessReadiness(sessions, null, null, nowMillis = nowMillis())!!
        assertThat(withRealInputs.score).isNotEqualTo(widgetOldInputs.score)
        // The same inputs Home builds by hand must give the identical verdict.
        val homeVitals = VitalsDeviation(
            restingHrDeltaBpm = 68f - 55f,
            hrvDeltaMs = 28f - 45f,
            tempDeltaCelsius = 37.2f - 36.5f
        )
        val homeVerdict = assessReadiness(sessions, debt, homeVitals, nowMillis = nowMillis())!!
        assertThat(withRealInputs.zone).isEqualTo(homeVerdict.zone)
        assertThat(withRealInputs.score).isEqualTo(homeVerdict.score)
    }

    @Test
    fun `partial activity data averages only what is present`() {
        val today = LocalDate.now()
        val sessions = (0..4).map { sessionOn(today.minusDays(it.toLong()), score = 80) }
        val stepsOnly = ActivityDeviation(priorDaySteps = 5_000, priorDayActiveMinutes = null)
        val result = assessReadiness(sessions, noDebt(), activity = stepsOnly, nowMillis = nowMillis())!!
        val contributor = result.contributors.first { it.label == "Yesterday's activity" }
        assertThat(contributor.score).isEqualTo(50)
        assertThat(contributor.detail).contains("steps")
    }
}
