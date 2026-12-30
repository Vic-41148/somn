package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 4.12 F15 (D10): one-compartment Bateman caffeine curve. Half-life is 5h by
 * default, ~3.5h for smokers, ~7.9h with hormonal contraception - the only
 * two profile toggles. No invented multipliers beyond those.
 */
class CaffeinePkUseCaseTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val doseAt8am = CaffeineDose(200.0, LocalDateTime.of(2026, 1, 5, 8, 0).atZone(zone).toInstant().toEpochMilli())

    private fun at(hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 1, 5, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun halfLifeDefaultsAndToggleOverrides() {
        assertEquals(5.0, CaffeinePkUseCase(CaffeineProfile()).halfLifeHours, 0.001)
        assertEquals(3.5, CaffeinePkUseCase(CaffeineProfile(smoker = true)).halfLifeHours, 0.001)
        assertEquals(
            7.9,
            CaffeinePkUseCase(CaffeineProfile(hormonalContraception = true)).halfLifeHours,
            0.001
        )
        // Both toggles: hormonal profile dominates (longer exposure is the safe read).
        assertEquals(
            7.9,
            CaffeinePkUseCase(
                CaffeineProfile(smoker = true, hormonalContraception = true)
            ).halfLifeHours,
            0.001
        )
    }

    @Test
    fun levelIsZeroBeforeAndAtDoseTime() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())

        assertEquals(0.0, useCase.levelAt(listOf(doseAt8am), at(7, 0)), 0.001)
        assertEquals(0.0, useCase.levelAt(listOf(doseAt8am), at(8, 0)), 0.001)
    }

    @Test
    fun levelHalvesEveryHalfLifeAfterAbsorption() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())
        val at13 = useCase.levelAt(listOf(doseAt8am), at(13, 0)) // +5h
        val at18 = useCase.levelAt(listOf(doseAt8am), at(18, 0)) // +10h

        assertTrue(at13 > 0.0)
        val ratio = at18 / at13
        assertTrue("expected ~0.5 after one half-life, got $ratio", ratio in 0.44..0.56)
    }

    @Test
    fun eveningDoseLeavesFarMoreAtBedtimeThanMorningDose() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())
        val morning = useCase.percentOfPeakAt(listOf(doseAt8am), at(23, 0))
        val eveningDose = CaffeineDose(200.0, at(18, 0))
        val evening = useCase.percentOfPeakAt(listOf(eveningDose), at(23, 0))

        assertTrue("morning $morning", morning in 5.0..45.0)
        assertTrue("evening $evening", evening > morning + 20.0)
    }

    @Test
    fun smokerClearsFasterThanHormonalProfile() {
        val bedtime = at(23, 0)
        val smoker = CaffeinePkUseCase(CaffeineProfile(smoker = true))
            .percentOfPeakAt(listOf(doseAt8am), bedtime)
        val hormonal = CaffeinePkUseCase(CaffeineProfile(hormonalContraception = true))
            .percentOfPeakAt(listOf(doseAt8am), bedtime)

        assertTrue("smoker $smoker hormonal $hormonal", smoker < hormonal)
    }

    @Test
    fun belowQuarterTimeIsWhenLevelCrossesQuarterPeak() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())

        val below = useCase.belowPercentAt(listOf(doseAt8am), percent = 25.0, fromMillis = at(12, 0))

        assertNotNull(below)
        val peak = useCase.peakLevel(listOf(doseAt8am), at(23, 0) + 48 * 60 * 60 * 1000L)
        val levelAtBelow = useCase.levelAt(listOf(doseAt8am), below!!)
        assertTrue(
            "level at crossing $levelAtBelow vs quarter peak ${peak * 0.25}",
            levelAtBelow <= peak * 0.25 + 1.0
        )
        assertTrue(below > at(12, 0))
    }

    @Test
    fun noDosesMeansNoOutlook() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())

        assertNull(useCase.outlook(emptyList(), at(23, 0)))
        assertEquals(0.0, useCase.percentOfPeakAt(emptyList(), at(23, 0)), 0.001)
    }

    @Test
    fun outlookReportsBedtimePercentAndBelowQuarterTime() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())

        val outlook = useCase.outlook(listOf(doseAt8am), at(23, 0))

        assertNotNull(outlook)
        assertTrue(outlook!!.percentOfPeakAtBedtime in 0.0..100.0)
        assertNotNull(outlook.belowQuarterAtMillis)
    }

    @Test
    fun typicalBedtimeUsesMedianOnsetAndFallsBackTo2300() {
        fun mainStart(day: Int, hour: Int, minute: Int): SleepSession {
            val millis = LocalDateTime.of(2026, 1, day, hour, minute)
                .atZone(zone).toInstant().toEpochMilli()
            return SleepSession(
                startTimeMillis = millis,
                endTimeMillis = millis + 480 * 60_000L,
                sleepDurationMinutes = 480,
                isCompleted = true
            )
        }

        val bedtime = CaffeinePkUseCase(CaffeineProfile()).typicalBedtimeMillis(
            sessions = listOf(
                mainStart(2, 23, 10),
                mainStart(3, 23, 20),
                mainStart(4, 23, 0)
            ),
            date = LocalDate.of(2026, 1, 5),
            zone = zone
        )
        assertEquals(at(23, 10), bedtime)

        val fallback = CaffeinePkUseCase(CaffeineProfile()).typicalBedtimeMillis(
            sessions = emptyList(),
            date = LocalDate.of(2026, 1, 5),
            zone = zone
        )
        assertEquals(at(23, 0), fallback)
    }

    @Test
    fun typicalBedtimeAfterMidnightTargetsNextMorningAndWrapsCorrectly() {
        fun startAt(day: Int, hour: Int, minute: Int, type: dev.vic41148.somn.core.domain.model.SessionType =
            dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP): SleepSession {
            val millis = LocalDateTime.of(2026, 1, day, hour, minute)
                .atZone(zone).toInstant().toEpochMilli()
            return SleepSession(
                startTimeMillis = millis,
                endTimeMillis = millis + 480 * 60_000L,
                sleepDurationMinutes = 480,
                isCompleted = true,
                sessionType = type
            )
        }

        val useCase = CaffeinePkUseCase(CaffeineProfile())
        // Typical bedtime 00:30 on Jan 5 must resolve to Jan 6 00:30 (tonight), not Jan 5 00:30 (past).
        val postMidnight = useCase.typicalBedtimeMillis(
            sessions = listOf(
                startAt(2, 0, 30),
                startAt(3, 0, 20),
                startAt(4, 0, 40, dev.vic41148.somn.core.domain.model.SessionType.DIARY)
            ),
            date = LocalDate.of(2026, 1, 5),
            zone = zone
        )
        val expectedJan6 = LocalDateTime.of(2026, 1, 6, 0, 30)
            .atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedJan6, postMidnight)

        // Afternoon coffee at 15:00 must have > 0% remaining at 00:30 next morning.
        val afternoonCoffee = CaffeineDose(150.0, at(15, 0))
        assertTrue(useCase.percentOfPeakAt(listOf(afternoonCoffee), postMidnight) > 10.0)

        // Mixed 23:30 + 00:30 schedule wraps cleanly across midnight (median = 00:30 or 23:30, never midday).
        val mixed = useCase.typicalBedtimeMillis(
            sessions = listOf(
                startAt(2, 23, 30),
                startAt(3, 23, 50),
                startAt(4, 0, 30)
            ),
            date = LocalDate.of(2026, 1, 5),
            zone = zone
        )
        assertEquals(at(23, 50), mixed)
    }

    @Test
    fun typicalBedtimeWithReferenceMillisAnchorsSameDayForPostMidnightAndShift() {
        fun startAt(day: Int, hour: Int, minute: Int, type: dev.vic41148.somn.core.domain.model.SessionType): SleepSession {
            val millis = LocalDateTime.of(2026, 1, day, hour, minute)
                .atZone(zone).toInstant().toEpochMilli()
            return SleepSession(
                startTimeMillis = millis,
                endTimeMillis = millis + 480 * 60_000L,
                sleepDurationMinutes = 480,
                isCompleted = true,
                sessionType = type
            )
        }
        val useCase = CaffeinePkUseCase(CaffeineProfile())
        val jan5 = LocalDate.of(2026, 1, 5)

        // Post-midnight bedtime 00:30 checked at 00:10 on Jan 5 -> Jan 5 00:30 (not Jan 6).
        val postMidBed = useCase.typicalBedtimeMillis(
            sessions = listOf(startAt(4, 0, 30, dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP)),
            date = jan5,
            zone = zone,
            referenceMillis = at(0, 10)
        )
        assertEquals(at(0, 30), postMidBed)

        // Shift worker bedtime 09:00 with coffee at 01:00 on Jan 5 -> Jan 5 09:00 (8h later, not 32h later).
        val shiftBed = useCase.typicalBedtimeMillis(
            sessions = listOf(startAt(4, 9, 0, dev.vic41148.somn.core.domain.model.SessionType.SHIFT)),
            date = jan5,
            zone = zone,
            referenceMillis = at(1, 0)
        )
        assertEquals(at(9, 0), shiftBed)
    }
}
