package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.Chronotype
import dev.vic41148.somn.core.domain.model.ChronotypeAssessment
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.UserProfile
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class SocialJetLagAndChronotypeTest {

    private val zone = ZoneId.of("UTC")

    private fun session(startDay: LocalDate, startHour: Int, startMin: Int, durationMinutes: Int): SleepSession {
        val start = startDay.atTime(startHour, startMin).atZone(zone).toInstant().toEpochMilli()
        val end = start + durationMinutes * 60_000L
        return SleepSession(
            startTimeMillis = start,
            endTimeMillis = end,
            sleepDurationMinutes = durationMinutes,
            timeInBedMinutes = durationMinutes,
            isCompleted = true,
            alarmUsed = false,
            timezoneId = zone.id
        )
    }

    @Test
    fun `social jet lag classifies Friday night into Saturday morning as weekend and Sunday night into Monday as weekday`() {
        val base = LocalDate.of(2026, 9, 7) // Monday
        val monday = base
        val tuesday = monday.plusDays(1)
        val wednesday = monday.plusDays(2)
        val thursday = monday.plusDays(3)
        val friday = monday.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY))
        val saturday = friday.plusDays(1)
        val sunday = friday.plusDays(2)

        val sessions = listOf(
            // Weekday wake mornings (Mon–Fri mornings: Sun night..Thu night -> 22:30 to 06:30, midpoint 02:30)
            session(sunday, 22, 30, 8 * 60),
            session(monday, 22, 30, 8 * 60),
            session(tuesday, 22, 30, 8 * 60),
            session(wednesday, 22, 30, 8 * 60),
            session(thursday, 22, 30, 8 * 60),
            // Weekend wake mornings across 2 weekends (Fri nights -> Sat 09:30, midpoint 04:30)
            session(friday, 23, 30, 10 * 60),
            session(saturday, 23, 30, 10 * 60),
            session(friday.plusWeeks(1), 23, 30, 10 * 60)
        )

        val result = SocialJetLagUseCase().calculate(sessions)
        assertThat(result).isNotNull()
        assertThat(result!!.weekdaySessions).isEqualTo(5)
        assertThat(result.weekendSessions).isEqualTo(3)
        assertThat(result.weekdayMidpoint).isEqualTo(LocalTime.of(2, 30))
        assertThat(result.weekendMidpoint).isEqualTo(LocalTime.of(4, 30))
        assertThat(result.jetLagMinutes).isEqualTo(120)
    }

    @Test
    fun `chronotype assessment treats extreme morning lark 2330 midpoint as definite morning not definite evening`() {
        val base = LocalDate.of(2026, 9, 1)
        val earlySessions = (0 until ChronotypeAssessment.MIN_ALARM_FREE_NIGHTS).map { offset ->
            // 19:30 -> 03:30 (midpoint = 23:30)
            session(base.plusDays(offset.toLong()), 19, 30, 8 * 60)
        }

        val assessment = ChronotypeAssessmentUseCase().assess(UserProfile(), earlySessions)
        assertThat(assessment.dataDriven).isEqualTo(Chronotype.DEFINITE_MORNING)
        assertThat(assessment.dataDrivenMidpoint).isEqualTo(LocalTime.of(23, 30))
    }

    @Test
    fun `chronotype assessment preserves late night owl classification after 0430`() {
        val base = LocalDate.of(2026, 9, 1)
        val lateSessions = (0 until ChronotypeAssessment.MIN_ALARM_FREE_NIGHTS).map { offset ->
            // 01:30 -> 09:30 (midpoint = 05:30)
            session(base.plusDays(offset.toLong()), 1, 30, 8 * 60)
        }

        val assessment = ChronotypeAssessmentUseCase().assess(UserProfile(), lateSessions)
        assertThat(assessment.dataDriven).isEqualTo(Chronotype.DEFINITE_EVENING)
        assertThat(assessment.dataDrivenMidpoint).isEqualTo(LocalTime.of(5, 30))
    }
}
