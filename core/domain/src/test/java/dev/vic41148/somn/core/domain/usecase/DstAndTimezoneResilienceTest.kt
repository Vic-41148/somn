package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone

/**
 * 5.3: DST transition (23h spring-forward, 25h fall-back) and cross-timezone
 * travel resilience across wake-day bucketing, caffeine bedtime projection,
 * sleep debt, and repeating alarm scheduling.
 */
class DstAndTimezoneResilienceTest {

    private val ny: ZoneId = ZoneId.of("America/New_York")
    private val london: ZoneId = ZoneId.of("Europe/London")

    @Test
    fun wakeDayAndWeeklyRhythmStayAccurateAcrossSpringForwardAndFallBack() {
        // Spring-forward: 2026-03-08 (23h day in America/New_York).
        val springStart = LocalDateTime.of(2026, 3, 7, 23, 0).atZone(ny).toInstant().toEpochMilli()
        val springEnd = LocalDateTime.of(2026, 3, 8, 7, 0).atZone(ny).toInstant().toEpochMilli()
        val springDuration = ((springEnd - springStart) / 60_000L).toInt()
        assertEquals(420, springDuration) // 7 elapsed hours across 02:00->03:00 jump.

        val springSession = SleepSession(
            id = 1L,
            startTimeMillis = springStart,
            endTimeMillis = springEnd,
            sleepDurationMinutes = springDuration,
            isCompleted = true,
            sessionType = SessionType.MAIN_SLEEP
        )
        assertEquals(LocalDate.of(2026, 3, 8), springSession.wakeDay(ny))
        val springRhythm = weeklyRhythm(listOf(springSession), zone = ny, today = LocalDate.of(2026, 3, 8), days = 3)
        assertNotNull(springRhythm.last().second)

        // Fall-back: 2026-11-01 (25h day in America/New_York).
        val fallStart = LocalDateTime.of(2026, 10, 31, 23, 0).atZone(ny).toInstant().toEpochMilli()
        val fallEnd = LocalDateTime.of(2026, 11, 1, 7, 0).atZone(ny).toInstant().toEpochMilli()
        val fallDuration = ((fallEnd - fallStart) / 60_000L).toInt()
        assertEquals(540, fallDuration) // 9 elapsed hours across repeated 01:00 hour.

        val fallSession = SleepSession(
            id = 2L,
            startTimeMillis = fallStart,
            endTimeMillis = fallEnd,
            sleepDurationMinutes = fallDuration,
            isCompleted = true,
            sessionType = SessionType.MAIN_SLEEP
        )
        assertEquals(LocalDate.of(2026, 11, 1), fallSession.wakeDay(ny))
        val byDay = mainSleepByWakeDay(listOf(fallSession), zone = ny)
        assertEquals(2L, byDay[LocalDate.of(2026, 11, 1)]?.id)
    }

    @Test
    fun caffeineTypicalBedtimeResolvesCleanlyAcrossDstTransitions() {
        val useCase = CaffeinePkUseCase(CaffeineProfile())
        val springBed = LocalDateTime.of(2026, 3, 8, 0, 30).atZone(ny).toInstant().toEpochMilli()
        val session = SleepSession(
            startTimeMillis = springBed,
            endTimeMillis = springBed + 7 * 3_600_000L,
            sleepDurationMinutes = 420,
            isCompleted = true,
            sessionType = SessionType.MAIN_SLEEP
        )

        val tonight = useCase.typicalBedtimeMillis(listOf(session), LocalDate.of(2026, 3, 7), ny)
        val local = Instant.ofEpochMilli(tonight).atZone(ny)
        assertEquals(LocalDate.of(2026, 3, 8), local.toLocalDate())
        assertEquals(0, local.hour)
        assertEquals(30, local.minute)
    }

    @Test
    fun repeatingAlarmAdvancesExactlyOneDayAcrossDstTransitions() {
        val previous = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        try {
            val allDays = (Calendar.SUNDAY..Calendar.SATURDAY).toSet()
            val alarm = Alarm(id = 10L, hour = 7, minute = 0, repeatDays = allDays)

            // Early smart-wake fire on spring-forward Sunday (06:40 EDT) must advance to Monday 07:00 EDT.
            val springScheduled = LocalDateTime.of(2026, 3, 8, 7, 0).atZone(ny).toInstant().toEpochMilli()
            val springFiredEarly = LocalDateTime.of(2026, 3, 8, 6, 40).atZone(ny).toInstant().toEpochMilli()
            val nextAfterSpring = Instant.ofEpochMilli(
                alarm.nextTriggerAfterFire(firedAtMillis = springFiredEarly, scheduledTriggerMillis = springScheduled)
            ).atZone(ny)
            assertEquals(LocalDate.of(2026, 3, 9), nextAfterSpring.toLocalDate())
            assertEquals(7, nextAfterSpring.hour)
            assertEquals(0, nextAfterSpring.minute)

            // Normal fire on fall-back Sunday (07:00 EST) must advance to Monday 07:00 EST.
            val fallScheduled = LocalDateTime.of(2026, 11, 1, 7, 0).atZone(ny).toInstant().toEpochMilli()
            val nextAfterFall = Instant.ofEpochMilli(
                alarm.nextTriggerAfterFire(firedAtMillis = fallScheduled, scheduledTriggerMillis = fallScheduled)
            ).atZone(ny)
            assertEquals(LocalDate.of(2026, 11, 2), nextAfterFall.toLocalDate())
            assertEquals(7, nextAfterFall.hour)
            assertEquals(0, nextAfterFall.minute)
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test
    fun crossTimezoneTravelNightKeepsElapsedDurationAndDestinationWakeDay() {
        // Flight/sleep starts 22:00 GMT in London, ends 02:00 EST in New York (9 elapsed hours).
        val startLondon = LocalDateTime.of(2026, 1, 10, 22, 0).atZone(london).toInstant().toEpochMilli()
        val endNy = LocalDateTime.of(2026, 1, 11, 2, 0).atZone(ny).toInstant().toEpochMilli()
        val elapsedMinutes = ((endNy - startLondon) / 60_000L).toInt()
        assertEquals(540, elapsedMinutes)

        val session = SleepSession(
            id = 5L,
            startTimeMillis = startLondon,
            endTimeMillis = endNy,
            sleepDurationMinutes = elapsedMinutes,
            isCompleted = true,
            sessionType = SessionType.MAIN_SLEEP
        )
        assertEquals(LocalDate.of(2026, 1, 11), session.wakeDay(ny))
        assertTrue(session.sleepDurationMinutes == 540)
    }
}
