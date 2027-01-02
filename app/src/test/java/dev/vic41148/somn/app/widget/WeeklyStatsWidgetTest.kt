package dev.vic41148.somn.app.widget

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WeeklyStatsWidgetTest {

    private val utc = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 6)

    private fun session(
        wake: LocalDate,
        type: SessionType = SessionType.MAIN_SLEEP,
        durationMinutes: Int = 480,
        score: Int = 88,
        timeInBedMinutes: Int = durationMinutes
    ) = SleepSession(
        startTimeMillis = wake.minusDays(1).atTime(23, 0).atZone(utc).toInstant().toEpochMilli(),
        endTimeMillis = wake.atTime(7, 0).atZone(utc).toInstant().toEpochMilli(),
        sleepDurationMinutes = durationMinutes,
        timeInBedMinutes = timeInBedMinutes,
        sleepScore = score,
        isCompleted = true,
        sessionType = type
    )

    private fun statsOf(sessions: List<SleepSession>, excludeSinceMillis: Long? = null) =
        computeWeeklyWidgetStats(sessions, zone = utc, today = today, excludeSinceMillis = excludeSinceMillis)

    @Test
    fun computeWeeklyWidgetStats_excludesDiaryScoresWhileKeepingDurationAndCount() {
        val tracked = session(today.minusDays(1), durationMinutes = 480, score = 88)
        val diary = session(today.minusDays(2), type = SessionType.DIARY, durationMinutes = 420, score = 40)

        val stats = statsOf(listOf(tracked, diary))!!

        assertEquals(2, stats.nights)
        assertEquals(450, stats.avgMinutes)
        assertEquals(88, stats.avgScore)
        assertEquals(88, stats.bestScore)
    }

    @Test
    fun computeWeeklyWidgetStats_returnsNullScoresForDiaryOnlyWeek() {
        val diary = session(today, type = SessionType.DIARY, durationMinutes = 420, score = 60)

        val stats = statsOf(listOf(diary))!!

        assertEquals(1, stats.nights)
        assertEquals(420, stats.avgMinutes)
        assertNull(stats.avgScore)
        assertNull(stats.bestScore)
    }

    @Test
    fun computeWeeklyWidgetStats_returnsNullForEmptyInput() {
        assertNull(statsOf(emptyList()))
    }

    @Test
    fun computeWeeklyWidgetStats_dedupesSplitNightsToLongestPerWakeDay() {
        val shortBlock = session(today, durationMinutes = 180, score = 50)
        val longBlock = session(today, durationMinutes = 420, score = 90)
        val otherNight = session(today.minusDays(1), durationMinutes = 360, score = 70)

        val stats = statsOf(listOf(shortBlock, longBlock, otherNight))!!

        assertEquals(2, stats.nights)
        assertEquals(390, stats.avgMinutes)
        assertEquals(80, stats.avgScore)
        assertEquals(90, stats.bestScore)
    }

    @Test
    fun computeWeeklyWidgetStats_windowIsWakeDayCalendarIncludingFirstDay() {
        // Wakes today-6 (starts today-7 evening) is inside; today-7 and future are not.
        val inside = session(today.minusDays(6))
        val outside = session(today.minusDays(7))
        val future = session(today.plusDays(1))

        val stats = statsOf(listOf(inside, outside, future))!!

        assertEquals(1, stats.nights)
    }

    @Test
    fun computeWeeklyWidgetStats_excludesRestModeNights() {
        val healthy = session(today.minusDays(1), durationMinutes = 360, score = 60)
        val sick = session(today, durationMinutes = 600, score = 100)

        val stats = statsOf(listOf(healthy, sick), excludeSinceMillis = sick.startTimeMillis)!!

        assertEquals(1, stats.nights)
        assertEquals(360, stats.avgMinutes)
        assertEquals(60, stats.avgScore)
        assertNull(statsOf(listOf(sick), excludeSinceMillis = sick.startTimeMillis))
    }

    @Test
    fun computeWeeklyWidgetStats_averagesCappedDurationNotRaw() {
        val inflated = session(today, durationMinutes = 480, timeInBedMinutes = 400)

        val stats = statsOf(listOf(inflated))!!

        assertEquals(400, stats.avgMinutes)
    }

    @Test
    fun computeWeeklyWidgetStats_shiftScoresAndNapCommuteNeverCount() {
        val shift = session(today, type = SessionType.SHIFT, score = 75)
        val nap = session(today.minusDays(1), type = SessionType.NAP, durationMinutes = 30, score = 0)
        val commute = session(today.minusDays(2), type = SessionType.COMMUTE, durationMinutes = 45, score = 20)

        val stats = statsOf(listOf(shift, nap, commute))!!

        assertEquals(1, stats.nights)
        assertEquals(75, stats.avgScore)
        assertTrue(statsOf(listOf(nap, commute)) == null)
    }
}
