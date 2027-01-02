package dev.vic41148.somn.core.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

class MenstrualCyclePhaseTest {

    private val periodStart = LocalDate.of(2026, 1, 1)

    private fun phaseAtDaysSinceStart(daysSinceStart: Long, cycleLength: Int = 28) =
        MenstrualCyclePhase.currentPhase(
            lastPeriodStart = periodStart,
            cycleLength = cycleLength,
            today = periodStart.plusDays(daysSinceStart)
        )

    @Test
    fun currentPhase_nullSafetyGuards() {
        assertThat(MenstrualCyclePhase.currentPhase(lastPeriodStart = null, today = periodStart)).isNull()
        assertThat(
            MenstrualCyclePhase.currentPhase(lastPeriodStart = periodStart, today = periodStart.minusDays(1))
        ).isNull()
    }

    @Test
    fun currentPhase_28DayCycleBoundaries() {
        // ovulationDay = 28-14 = 14, lutealStart = 15, premenstrualStart = 21
        val expected = listOf(
            0L to MenstrualCyclePhase.MENSTRUAL,
            4L to MenstrualCyclePhase.MENSTRUAL,
            5L to MenstrualCyclePhase.FOLLICULAR,
            12L to MenstrualCyclePhase.FOLLICULAR,
            13L to MenstrualCyclePhase.OVULATION,
            14L to MenstrualCyclePhase.LUTEAL,
            19L to MenstrualCyclePhase.LUTEAL,
            20L to MenstrualCyclePhase.PREMENSTRUAL,
            27L to MenstrualCyclePhase.PREMENSTRUAL,
            28L to MenstrualCyclePhase.MENSTRUAL
        )
        for ((daysSinceStart, expectedPhase) in expected) {
            assertThat(phaseAtDaysSinceStart(daysSinceStart)).isEqualTo(expectedPhase)
        }
    }

    @Test
    fun currentPhase_shortCycleRescalesBoundaries() {
        // 21-day cycle: ovulationDay = 21-14 = 7, lutealStart = 8, premenstrualStart = 14
        val expected = listOf(
            6L to MenstrualCyclePhase.OVULATION,
            13L to MenstrualCyclePhase.PREMENSTRUAL
        )
        for ((daysSinceStart, expectedPhase) in expected) {
            assertThat(phaseAtDaysSinceStart(daysSinceStart, cycleLength = 21)).isEqualTo(expectedPhase)
        }
    }

    @Test
    fun cycleDay_handlesNullBeforeStartWithinAndWrap() {
        assertThat(MenstrualCyclePhase.cycleDay(lastPeriodStart = null, today = periodStart)).isNull()
        assertThat(
            MenstrualCyclePhase.cycleDay(lastPeriodStart = periodStart, today = periodStart.minusDays(1))
        ).isNull()
        assertThat(
            MenstrualCyclePhase.cycleDay(lastPeriodStart = periodStart, today = periodStart.plusDays(9))
        ).isEqualTo(10)
        assertThat(
            MenstrualCyclePhase.cycleDay(lastPeriodStart = periodStart, today = periodStart.plusDays(28))
        ).isEqualTo(1)
    }
}
