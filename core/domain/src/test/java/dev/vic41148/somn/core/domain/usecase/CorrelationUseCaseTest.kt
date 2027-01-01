package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.HabitEntry
import dev.vic41148.somn.core.domain.model.HabitLog
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class CorrelationUseCaseTest {

    private val useCase = CorrelationUseCase()
    private val startDate: LocalDate = LocalDate.of(2026, 1, 1)

    private fun sessionAt(
        date: LocalDate,
        onsetMinutes: Int = 20,
        efficiency: Float = 90f,
        wakeEvents: Int = 1,
        score: Int = 80,
        sessionType: dev.vic41148.somn.core.domain.model.SessionType =
            dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP
    ) = SleepSession(
        startTimeMillis = date.atTime(23, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        sleepDurationMinutes = 420,
        timeInBedMinutes = 450,
        sleepOnsetMinutes = onsetMinutes,
        sleepEfficiency = efficiency,
        wakeEvents = wakeEvents,
        sleepScore = score,
        isCompleted = true,
        sessionType = sessionType
    )

    @Test
    fun calculate_fewerThanSevenDataPoints_returnsNullForEveryCorrelation() {
        val sessions = (0 until 6).map { i -> sessionAt(startDate.plusDays(i.toLong())) }
        val report = useCase.calculate(sessions, emptyList())

        assertThat(report.caffeineToOnset).isNull()
        assertThat(report.alcoholToEfficiency).isNull()
        assertThat(report.stressToWakes).isNull()
        assertThat(report.exerciseToScore).isNull()
        assertThat(report.hasAnyData).isFalse()
    }

    @Test
    fun calculate_zeroHabitLogs_producesNoFakeNoLinkCards() {
        // F-16: unlogged days must not default to 0f and fabricate 3 "No link" cards.
        val sessions = (0 until 7).map { i -> sessionAt(startDate.plusDays(i.toLong()), onsetMinutes = 10 + i * 5) }
        val report = useCase.calculate(sessions, emptyList())

        assertThat(report.caffeineToOnset).isNull()
        assertThat(report.alcoholToEfficiency).isNull()
        assertThat(report.stressToWakes).isNull()
        assertThat(report.exerciseToScore).isNull()
        assertThat(report.hasAnyData).isFalse()
    }

    @Test
    fun calculate_lateCaffeinePerfectlyTracksLongerOnset_reportsStrongPositiveCorrelation() {
        // Session on day D pairs with habit logs dated D-1 (the night before sleep).
        val sessions = (0 until 7).map { i -> sessionAt(startDate.plusDays(i.toLong()), onsetMinutes = 10 + i * 10) }
        val habitLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                entry = HabitEntry.Caffeine(mg = i * 20, timeOfDay = LocalTime.of(15, 0))
            )
        }
        val report = useCase.calculate(sessions, habitLogs)

        val result = report.caffeineToOnset
        assertThat(result).isNotNull()
        assertThat(result!!.correlation).isWithin(0.01f).of(1.0f)
        assertThat(result.isPositive).isTrue()
        assertThat(result.strength).isEqualTo(CorrelationStrength.STRONG)
        assertThat(result.dataPoints).isEqualTo(7)
    }

    @Test
    fun calculate_earlyCaffeineIsExcludedFromLateCaffeineCorrelation() {
        // Caffeine logged before 14:00 must not count toward the "late caffeine" predictor.
        val sessions = (0 until 7).map { i -> sessionAt(startDate.plusDays(i.toLong()), onsetMinutes = 10 + i * 10) }
        val habitLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                // Increasing mg but all logged at 8 AM, should be filtered out entirely.
                entry = HabitEntry.Caffeine(mg = i * 20, timeOfDay = LocalTime.of(8, 0))
            )
        }
        val report = useCase.calculate(sessions, habitLogs)

        val result = report.caffeineToOnset
        assertThat(result).isNotNull()
        assertThat(result!!.correlation).isEqualTo(0f)
    }

    @Test
    fun calculate_alcoholPerfectlyTracksLowerEfficiency_reportsStrongNegativeCorrelation() {
        val sessions = (0 until 7).map { i -> sessionAt(startDate.plusDays(i.toLong()), efficiency = 95f - i * 5f) }
        val habitLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                entry = HabitEntry.Alcohol(units = i.toFloat(), timeOfDay = LocalTime.of(21, 0))
            )
        }
        val report = useCase.calculate(sessions, habitLogs)

        val result = report.alcoholToEfficiency
        assertThat(result).isNotNull()
        assertThat(result!!.correlation).isWithin(0.01f).of(-1.0f)
        assertThat(result.isPositive).isFalse()
        assertThat(result.strength).isEqualTo(CorrelationStrength.STRONG)
    }

    @Test
    fun calculate_higherStressTracksMoreWakeEvents_reportsStrongPositiveCorrelation() {
        val stressLevels = listOf(1, 1, 2, 3, 4, 5, 5)
        val wakeEvents = listOf(0, 0, 1, 2, 3, 4, 4)
        val sessions = (0 until 7).map { i -> sessionAt(startDate.plusDays(i.toLong()), wakeEvents = wakeEvents[i]) }
        val habitLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                entry = HabitEntry.Stress(level = stressLevels[i])
            )
        }
        val report = useCase.calculate(sessions, habitLogs)

        val result = report.stressToWakes
        assertThat(result).isNotNull()
        assertThat(result!!.isPositive).isTrue()
        assertThat(result.strength).isEqualTo(CorrelationStrength.STRONG)
    }

    @Test
    fun calculate_exerciseTracksHigherSleepScore_reportsStrongPositiveCorrelation() {
        val durations = listOf(0, 10, 20, 30, 40, 50, 60)
        val scores = listOf(50, 55, 60, 70, 75, 85, 95)
        val sessions = (0 until 7).map { i -> sessionAt(startDate.plusDays(i.toLong()), score = scores[i]) }
        val habitLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                entry = HabitEntry.Exercise(
                    type = dev.vic41148.somn.core.domain.model.ExerciseType.RUNNING,
                    durationMinutes = durations[i],
                    timeOfDay = LocalTime.of(18, 0)
                )
            )
        }
        val report = useCase.calculate(sessions, habitLogs)

        val result = report.exerciseToScore
        assertThat(result).isNotNull()
        assertThat(result!!.isPositive).isTrue()
        assertThat(result.strength).isEqualTo(CorrelationStrength.STRONG)
        assertThat(report.hasAnyData).isTrue()
        assertThat(report.availableCorrelations).contains(result)
    }

    private fun caffeineReport(nights: Int): CorrelationResult {
        val sessions = (0 until nights).map { i ->
            sessionAt(startDate.plusDays(i.toLong()), onsetMinutes = 10 + i * 10)
        }
        val habitLogs = (0 until nights).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                entry = HabitEntry.Caffeine(mg = i * 20, timeOfDay = LocalTime.of(15, 0))
            )
        }
        return useCase.calculate(sessions, habitLogs).caffeineToOnset!!
    }

    @Test
    fun calculate_sevenNights_usesEarlyPatternWordingWithoutCausalVerbs() {
        val result = caffeineReport(7)

        assertThat(result.dataPoints).isEqualTo(7)
        assertThat(result.insight).startsWith("Early pattern")
        assertThat(result.insight).contains("7 nights")
        assertThat(result.insight).contains("Worth testing")
        assertThat(result.insight).doesNotContain("associated with")
        assertThat(result.insight).doesNotContain("linked to")
        assertThat(result.russianInsight).startsWith("Ранняя закономерность")
        assertThat(result.russianInsight).contains("7 ночей")
    }

    @Test
    fun calculate_thirteenNights_stillUsesEarlyPatternWording() {
        val result = caffeineReport(13)

        assertThat(result.dataPoints).isEqualTo(13)
        assertThat(result.insight).startsWith("Early pattern")
        assertThat(result.insight).contains("13 nights")
        assertThat(result.russianInsight).contains("13 ночей")
    }

    @Test
    fun calculate_fourteenNights_usesFirmerWording() {
        val result = caffeineReport(14)

        assertThat(result.dataPoints).isEqualTo(14)
        assertThat(result.insight).doesNotContain("Early pattern")
        assertThat(result.insight).contains("associated with")
        assertThat(result.russianInsight).doesNotContain("Ранняя закономерность")
    }

    @Test
    fun calculate_preMidnightBedtimePairsWithSameEveningHabitsByWakeDay() {
        // F-16: 23:00 bedtime on day D waking 07:00 on day D+1 belongs to wakeDay D+1, so
        // wakeDay.minusDays(1) == day D (same evening's 16:00 caffeine).
        val zone = ZoneId.systemDefault()
        val sessions = (0 until 7).map { i ->
            val evening = startDate.plusDays(i.toLong())
            val startMs = evening.atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
            val endMs = evening.plusDays(1).atTime(7, 0).atZone(zone).toInstant().toEpochMilli()
            SleepSession(
                startTimeMillis = startMs,
                endTimeMillis = endMs,
                sleepDurationMinutes = 480,
                sleepOnsetMinutes = 10 + i * 10,
                timezoneId = zone.id,
                isCompleted = true
            )
        }
        val habitLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()),
                entry = HabitEntry.Caffeine(mg = i * 30, timeOfDay = LocalTime.of(16, 0))
            )
        }

        val report = useCase.calculate(sessions, habitLogs)
        val result = report.caffeineToOnset
        assertThat(result).isNotNull()
        assertThat(result!!.correlation).isWithin(0.01f).of(1.0f)
        assertThat(result.isFavorable).isFalse()
    }

    @Test
    fun calculate_diaryNightsNeverFeedAlcoholEfficiencyOrExerciseScoreCorrelations() {
        // Perfectly tracking diary data would produce strong correlations if the
        // synthetic score / self-reported efficiency leaked in as data points.
        val diary = dev.vic41148.somn.core.domain.model.SessionType.DIARY
        val sessions = (0 until 7).map { i ->
            sessionAt(
                startDate.plusDays(i.toLong()),
                efficiency = 95f - i * 5f,
                score = 40 + i * 8,
                sessionType = diary
            )
        }
        val habitLogs = (0 until 7).flatMap { i ->
            listOf(
                HabitLog(
                    date = startDate.plusDays(i.toLong()).minusDays(1),
                    entry = HabitEntry.Alcohol(units = i.toFloat(), timeOfDay = LocalTime.of(21, 0))
                ),
                HabitLog(
                    date = startDate.plusDays(i.toLong()).minusDays(1),
                    entry = HabitEntry.Exercise(
                        type = dev.vic41148.somn.core.domain.model.ExerciseType.RUNNING,
                        durationMinutes = i * 10,
                        timeOfDay = LocalTime.of(18, 0)
                    )
                )
            )
        }

        val report = useCase.calculate(sessions, habitLogs)

        assertThat(report.alcoholToEfficiency).isNull()
        assertThat(report.exerciseToScore).isNull()
    }

    @Test
    fun calculate_excludesUnestimatedTrackedNightsFromCaffeineOnsetWhileKeepingManualAndDiary() {
        val unestimatedTracked = (0 until 7).map { i ->
            sessionAt(
                startDate.plusDays(i.toLong()),
                onsetMinutes = 0,
                efficiency = 100f,
                score = 100
            ).copy(id = 100L + i, deepSleepPercent = 0f, lightSleepPercent = 0f, remSleepPercent = 0f)
        }
        val caffeineLogs = (0 until 7).map { i ->
            HabitLog(
                date = startDate.plusDays(i.toLong()).minusDays(1),
                entry = HabitEntry.Caffeine(mg = i * 40, timeOfDay = LocalTime.of(16, 0))
            )
        }
        val trackedReport = useCase.calculate(
            sessions = unestimatedTracked,
            habitLogs = caffeineLogs,
            sessionIdsWithEpochs = unestimatedTracked.map { it.id }.toSet()
        )
        assertThat(trackedReport.caffeineToOnset).isNull()

        // Same sessions without epochs (manual/user-entered onset) stay included.
        val manualSessions = unestimatedTracked.mapIndexed { i, s ->
            s.copy(id = 200L + i, sleepOnsetMinutes = 10 + i * 5)
        }
        val manualReport = useCase.calculate(
            sessions = manualSessions,
            habitLogs = caffeineLogs,
            sessionIdsWithEpochs = emptySet()
        )
        assertThat(manualReport.caffeineToOnset).isNotNull()
    }
}
