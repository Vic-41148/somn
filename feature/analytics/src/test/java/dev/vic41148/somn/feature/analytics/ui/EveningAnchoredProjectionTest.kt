package dev.vic41148.somn.feature.analytics.ui

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 4.10 (F11): evening-anchored (18:00-to-18:00) projection - an overnight
 * block belongs to the evening it started in and is never split at midnight.
 */
class EveningAnchoredProjectionTest {

    private val utc: ZoneId = ZoneId.of("UTC")

    private fun session(
        start: LocalDateTime,
        end: LocalDateTime,
        type: SessionType = SessionType.MAIN_SLEEP,
        id: Long = 1L
    ): SleepSession {
        val startMillis = start.atZone(utc).toInstant().toEpochMilli()
        val endMillis = end.atZone(utc).toInstant().toEpochMilli()
        return SleepSession(
            id = id,
            startTimeMillis = startMillis,
            endTimeMillis = endMillis,
            sleepDurationMinutes = ((endMillis - startMillis) / 60_000L).toInt(),
            isCompleted = true,
            sessionType = type
        )
    }

    @Test
    fun overnightBlockBelongsToStartingEvening() {
        val night = session(
            LocalDateTime.of(2026, 1, 5, 23, 0),
            LocalDateTime.of(2026, 1, 6, 7, 0)
        )

        val bars = eveningAnchoredBars(
            sessions = listOf(night),
            zone = utc,
            anchorDate = LocalDate.of(2026, 1, 6),
            dayCount = 3
        )
        val jan5 = bars.single { it.date == LocalDate.of(2026, 1, 5) }

        // Window starts 18:00 Jan 5: 23:00 is minute 300, 07:00 next day is 780.
        assertEquals(300f, jan5.startMinute, 0.01f)
        assertEquals(780f, jan5.endMinute, 0.01f)
        assertTrue(bars.none { it.date == LocalDate.of(2026, 1, 6) && it.sessionId == 1L })
    }

    @Test
    fun blockStartingBeforeEveningClipsToWindowStart() {
        val eveningNap = session(
            LocalDateTime.of(2026, 1, 5, 17, 0),
            LocalDateTime.of(2026, 1, 5, 19, 30),
            type = SessionType.NAP,
            id = 9L
        )

        val bars = eveningAnchoredBars(
            sessions = listOf(eveningNap),
            zone = utc,
            anchorDate = LocalDate.of(2026, 1, 5),
            dayCount = 1
        )
        val bar = bars.single()

        assertEquals(0f, bar.startMinute, 0.01f)
        assertEquals(90f, bar.endMinute, 0.01f)
        assertTrue(bar.isNap)
    }

    @Test
    fun commuteProjectsAsNapBar() {
        val commute = session(
            LocalDateTime.of(2026, 1, 5, 19, 0),
            LocalDateTime.of(2026, 1, 5, 19, 45),
            type = SessionType.COMMUTE,
            id = 12L
        )

        val bar = eveningAnchoredBars(
            sessions = listOf(commute),
            zone = utc,
            anchorDate = LocalDate.of(2026, 1, 5),
            dayCount = 1
        ).single()

        assertTrue(bar.isNap)
    }

    @Test
    fun rowsSpanAnchorBackwardsOldestFirst() {
        val bars = eveningAnchoredBars(
            sessions = emptyList(),
            zone = utc,
            anchorDate = LocalDate.of(2026, 1, 10),
            dayCount = 4
        )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 7), LocalDate.of(2026, 1, 8),
                LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 10)
            ),
            bars.map { it.date }
        )
    }

    @Test
    fun postMidnightStartAnchorsToPreviousEveningDate() {
        val oneAm = LocalDateTime.of(2026, 1, 6, 1, 0)
            .atZone(utc).toInstant().toEpochMilli()
        val elevenPm = LocalDateTime.of(2026, 1, 6, 23, 0)
            .atZone(utc).toInstant().toEpochMilli()

        assertEquals(LocalDate.of(2026, 1, 5), eveningAnchorDate(oneAm, utc))
        assertEquals(LocalDate.of(2026, 1, 6), eveningAnchorDate(elevenPm, utc))
    }

    @Test
    fun dstFallBackWindowUsesActual25HourLength() {
        val ny = ZoneId.of("America/New_York")
        // 2026-11-01 is US fall-back day (25h from Oct 31 18:00 to Nov 1 18:00).
        val startMillis = LocalDateTime.of(2026, 10, 31, 23, 0).atZone(ny).toInstant().toEpochMilli()
        val endMillis = LocalDateTime.of(2026, 11, 1, 7, 0).atZone(ny).toInstant().toEpochMilli()
        val night = SleepSession(
            id = 7L,
            startTimeMillis = startMillis,
            endTimeMillis = endMillis,
            sleepDurationMinutes = 540,
            isCompleted = true,
            sessionType = SessionType.MAIN_SLEEP
        )

        val bars = eveningAnchoredBars(
            sessions = listOf(night),
            zone = ny,
            anchorDate = LocalDate.of(2026, 10, 31),
            dayCount = 1
        )
        val bar = bars.single()
        assertEquals(1500f, bar.windowMinutes, 0.01f)
        assertTrue(bar.endMinute / bar.windowMinutes <= 1f)
    }
}
