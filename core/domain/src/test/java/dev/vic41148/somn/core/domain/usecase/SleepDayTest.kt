package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class SleepDayTest {

    private val utc = ZoneId.of("UTC")

    private fun at(
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId = utc,
        year: Int = 2026
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    private fun session(
        id: Long,
        start: Long,
        end: Long,
        durationMinutes: Int = ((end - start) / 60_000).toInt(),
        type: SessionType = SessionType.MAIN_SLEEP,
        completed: Boolean = true
    ) = SleepSession(
        id = id,
        startTimeMillis = start,
        endTimeMillis = end,
        sleepDurationMinutes = durationMinutes,
        isCompleted = completed,
        sessionType = type
    )

    @Test
    fun `overnight session belongs to the day it ended`() {
        val s = session(1, at(11, 29, 23, 48), at(11, 30, 5, 33))
        assertThat(s.wakeDay(utc)).isEqualTo(LocalDate.of(2026, 11, 30))
    }

    @Test
    fun `session that starts and ends after midnight stays on its own day`() {
        val s = session(1, at(11, 29, 0, 21), at(11, 29, 6, 26))
        assertThat(s.wakeDay(utc)).isEqualTo(LocalDate.of(2026, 11, 29))
    }

    @Test
    fun `missing end time falls back to the start day`() {
        val s = session(1, at(11, 29, 23, 48), end = 0L)
        assertThat(s.wakeDay(utc)).isEqualTo(LocalDate.of(2026, 11, 29))
    }

    @Test
    fun `zone decides the day, UTC evening wake is next morning in Kolkata`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val s = session(1, at(12, 1, 14, 0), at(12, 1, 20, 0))
        assertThat(s.wakeDay(utc)).isEqualTo(LocalDate.of(2026, 12, 1))
        assertThat(s.wakeDay(kolkata)).isEqualTo(LocalDate.of(2026, 12, 2))
    }

    @Test
    fun `issue 143 data fills Saturday to Tuesday with Monday no longer empty`() {
        val sessions = listOf(
            session(1, at(11, 28, 0, 6), at(11, 28, 6, 37)),
            session(2, at(11, 29, 0, 21), at(11, 29, 6, 26)),
            session(3, at(11, 29, 23, 48), at(11, 30, 5, 33)),
            session(4, at(12, 1, 0, 50), at(12, 1, 6, 54))
        )
        val rows = weeklyRhythm(sessions, utc, today = LocalDate.of(2026, 12, 1))

        assertThat(rows).hasSize(7)
        assertThat(rows.first().first).isEqualTo(LocalDate.of(2026, 11, 25))
        assertThat(rows.last().first).isEqualTo(LocalDate.of(2026, 12, 1))
        val idByDay = rows.associate { (day, s) -> day to s?.id }
        assertThat(idByDay[LocalDate.of(2026, 11, 28)]).isEqualTo(1L)
        assertThat(idByDay[LocalDate.of(2026, 11, 29)]).isEqualTo(2L)
        assertThat(idByDay[LocalDate.of(2026, 11, 30)]).isEqualTo(3L)
        assertThat(idByDay[LocalDate.of(2026, 12, 1)]).isEqualTo(4L)
        assertThat(rows.count { it.second != null }).isEqualTo(4)
    }

    @Test
    fun `today shows last night once you have woken up`() {
        val lastNight = session(1, at(12, 5, 23, 30), at(12, 6, 7, 0))
        val rows = weeklyRhythm(listOf(lastNight), utc, today = LocalDate.of(2026, 12, 6))
        assertThat(rows.last().first).isEqualTo(LocalDate.of(2026, 12, 6))
        assertThat(rows.last().second?.id).isEqualTo(1L)
    }

    @Test
    fun `a nap never displaces the night on the same day`() {
        val night = session(1, at(12, 1, 0, 0), at(12, 1, 6, 30))
        val nap = session(2, at(12, 1, 14, 0), at(12, 1, 15, 0), type = SessionType.NAP)
        val byDay = mainSleepByWakeDay(listOf(night, nap), utc)
        assertThat(byDay[LocalDate.of(2026, 12, 1)]?.id).isEqualTo(1L)
    }

    @Test
    fun `nap and commute alone leave the day empty`() {
        val commute = session(1, at(12, 1, 8, 0), at(12, 1, 9, 0), type = SessionType.COMMUTE)
        val nap = session(2, at(12, 1, 10, 0), at(12, 1, 12, 0), type = SessionType.NAP)
        assertThat(mainSleepByWakeDay(listOf(commute, nap), utc)).isEmpty()
    }

    @Test
    fun `shift work fills mainSleepByWakeDay as a primary sleep`() {
        val shift = session(7, at(12, 1, 8, 0), at(12, 1, 15, 0), type = SessionType.SHIFT)
        val byDay = mainSleepByWakeDay(listOf(shift), utc)
        assertThat(byDay[LocalDate.of(2026, 12, 1)]?.id).isEqualTo(7L)
    }

    @Test
    fun `longest main sleep wins when a night is split`() {
        val first = session(1, at(11, 30, 23, 0), at(12, 1, 2, 0))
        val second = session(2, at(12, 1, 3, 30), at(12, 1, 7, 30))
        val byDay = mainSleepByWakeDay(listOf(first, second), utc)
        assertThat(byDay).hasSize(1)
        assertThat(byDay[LocalDate.of(2026, 12, 1)]?.id).isEqualTo(2L)
    }

    @Test
    fun `equal durations tie-break to the later end`() {
        val earlier = session(1, at(12, 1, 0, 0), at(12, 1, 3, 0))
        val later = session(2, at(12, 1, 4, 0), at(12, 1, 7, 0))
        val byDay = mainSleepByWakeDay(listOf(earlier, later), utc)
        assertThat(byDay[LocalDate.of(2026, 12, 1)]?.id).isEqualTo(2L)
    }

    @Test
    fun `unfinished sessions are ignored`() {
        val running = session(1, at(12, 1, 23, 0), end = 0L, completed = false)
        assertThat(mainSleepByWakeDay(listOf(running), utc)).isEmpty()
    }

    @Test
    fun `window covers exactly the requested days ending today`() {
        val outside = session(1, at(11, 1, 0, 0), at(11, 1, 7, 0))
        val rows = weeklyRhythm(listOf(outside), utc, today = LocalDate.of(2026, 12, 6))
        assertThat(rows.map { it.first }).containsExactly(
            LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 12, 1),
            LocalDate.of(2026, 12, 2),
            LocalDate.of(2026, 12, 3),
            LocalDate.of(2026, 12, 4),
            LocalDate.of(2026, 12, 5),
            LocalDate.of(2026, 12, 6)
        ).inOrder()
        assertThat(rows.count { it.second != null }).isEqualTo(0)
    }

    @Test
    fun `night spanning the autumn DST change keeps its wake day`() {
        val berlin = ZoneId.of("Europe/Berlin")
        // 2026-10-25: clocks go back 03:00 -> 02:00, the night is 25h long on the wall clock.
        val s = session(1, at(10, 24, 23, 30, berlin), at(10, 25, 7, 0, berlin))
        assertThat(s.wakeDay(berlin)).isEqualTo(LocalDate.of(2026, 10, 25))
    }

    // E1 DST regression: wake-day bucketing across both transition kinds in
    // both zones must land on the local wake date, with the session kept
    // (not dropped or split) by the wake-day projection.

    @Test
    fun `new york spring forward night keeps its wake day`() {
        val newYork = ZoneId.of("America/New_York")
        // 2026-03-08: clocks jump 02:00 EST -> 03:00 EDT (23h day).
        val s = session(1, at(3, 7, 23, 30, newYork), at(3, 8, 7, 0, newYork))
        assertThat(s.wakeDay(newYork)).isEqualTo(LocalDate.of(2026, 3, 8))
        assertThat(mainSleepByWakeDay(listOf(s), newYork)[LocalDate.of(2026, 3, 8)]?.id)
            .isEqualTo(1L)
    }

    @Test
    fun `new york fall back night keeps its wake day`() {
        val newYork = ZoneId.of("America/New_York")
        // 2026-11-01: clocks repeat 01:00-02:00 EST after EDT (25h day).
        val s = session(1, at(10, 31, 23, 30, newYork), at(11, 1, 7, 0, newYork))
        assertThat(s.wakeDay(newYork)).isEqualTo(LocalDate.of(2026, 11, 1))
        assertThat(mainSleepByWakeDay(listOf(s), newYork)[LocalDate.of(2026, 11, 1)]?.id)
            .isEqualTo(1L)
    }

    @Test
    fun `berlin spring forward night keeps its wake day`() {
        val berlin = ZoneId.of("Europe/Berlin")
        // 2026-03-29: clocks jump 02:00 CET -> 03:00 CEST (23h day).
        val s = session(1, at(3, 28, 23, 30, berlin), at(3, 29, 7, 0, berlin))
        assertThat(s.wakeDay(berlin)).isEqualTo(LocalDate.of(2026, 3, 29))
        assertThat(mainSleepByWakeDay(listOf(s), berlin)[LocalDate.of(2026, 3, 29)]?.id)
            .isEqualTo(1L)
    }

    @Test
    fun `berlin fall back week buckets each night on its own wake day`() {
        val berlin = ZoneId.of("Europe/Berlin")
        val before = session(2, at(10, 23, 23, 30, berlin), at(10, 24, 7, 0, berlin))
        val transition = session(1, at(10, 24, 23, 30, berlin), at(10, 25, 7, 0, berlin))
        val after = session(3, at(10, 25, 23, 30, berlin), at(10, 26, 7, 0, berlin))
        val byDay = mainSleepByWakeDay(listOf(before, transition, after), berlin)
        assertThat(byDay.keys).containsExactly(
            LocalDate.of(2026, 10, 24),
            LocalDate.of(2026, 10, 25),
            LocalDate.of(2026, 10, 26)
        )
        assertThat(byDay[LocalDate.of(2026, 10, 25)]?.id).isEqualTo(1L)
    }

    @Test
    fun `rest mode nights are excluded from wake day map and weekly rhythm`() {
        val healthy = session(1, at(11, 30, 23, 0), at(12, 1, 7, 0))
        val sick = session(2, at(12, 1, 23, 0), at(12, 2, 7, 0))
        val sessions = listOf(healthy, sick)

        val byDay = mainSleepByWakeDay(sessions, utc, excludeSinceMillis = sick.startTimeMillis)
        assertThat(byDay.keys).containsExactly(LocalDate.of(2026, 12, 1))

        val rows = weeklyRhythm(
            sessions, utc,
            today = LocalDate.of(2026, 12, 2),
            excludeSinceMillis = sick.startTimeMillis
        )
        assertThat(rows.last().second).isNull()
        assertThat(rows[rows.lastIndex - 1].second?.id).isEqualTo(1L)
    }

    @Test
    fun `weekly rhythm crosses the year boundary by wake day`() {
        fun wakingOn(day: LocalDate, id: Long): SleepSession {
            val start = day.minusDays(1).atTime(23, 30).atZone(utc).toInstant().toEpochMilli()
            val end = day.atTime(7, 0).atZone(utc).toInstant().toEpochMilli()
            return session(id, start, end)
        }
        val firstWake = LocalDate.of(2026, 12, 28)
        val sessions = (0L..6L).map { wakingOn(firstWake.plusDays(it), it + 1) }

        val rows = weeklyRhythm(sessions, utc, today = LocalDate.of(2027, 1, 3))

        assertThat(rows.map { it.first }).containsExactly(
            LocalDate.of(2026, 12, 28),
            LocalDate.of(2026, 12, 29),
            LocalDate.of(2026, 12, 30),
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2027, 1, 1),
            LocalDate.of(2027, 1, 2),
            LocalDate.of(2027, 1, 3)
        ).inOrder()
        assertThat(rows.count { it.second != null }).isEqualTo(7)
    }
}
