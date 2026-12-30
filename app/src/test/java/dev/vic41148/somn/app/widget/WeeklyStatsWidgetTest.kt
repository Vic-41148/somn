package dev.vic41148.somn.app.widget

import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.SessionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeeklyStatsWidgetTest {

    private fun entity(
        id: Long,
        type: SessionType,
        durationMinutes: Int,
        score: Int
    ) = SleepSessionEntity(
        id = id,
        startTimeMillis = 1_767_841_200_000L + id * 86_400_000L,
        endTimeMillis = 1_767_841_200_000L + id * 86_400_000L + durationMinutes * 60_000L,
        sleepDurationMinutes = durationMinutes,
        sleepScore = score,
        isCompleted = true,
        sessionType = type.name
    )

    @Test
    fun computeWeeklyWidgetStats_excludesDiaryScoresWhileKeepingDurationAndCount() {
        val tracked = entity(1L, SessionType.MAIN_SLEEP, durationMinutes = 480, score = 88)
        val diary = entity(2L, SessionType.DIARY, durationMinutes = 420, score = 40)

        val stats = computeWeeklyWidgetStats(listOf(tracked, diary))!!
        assertEquals(2, stats.nights)
        assertEquals(450, stats.avgMinutes)
        assertEquals(88, stats.avgScore)
        assertEquals(88, stats.bestScore)
    }

    @Test
    fun computeWeeklyWidgetStats_returnsNullScoresForDiaryOnlyWeek() {
        val diary = entity(1L, SessionType.DIARY, durationMinutes = 420, score = 60)

        val stats = computeWeeklyWidgetStats(listOf(diary))!!
        assertEquals(1, stats.nights)
        assertEquals(420, stats.avgMinutes)
        assertNull(stats.avgScore)
        assertNull(stats.bestScore)
    }
}
