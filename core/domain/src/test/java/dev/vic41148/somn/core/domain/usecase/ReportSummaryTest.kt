package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReportSummaryTest {

    private val zone: ZoneId = java.time.ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 15)

    private fun sessionOn(
        date: LocalDate,
        score: Int = 70,
        durationMinutes: Int = 420,
        efficiency: Float = 90f
    ) = SleepSession(
        startTimeMillis = date.atTime(23, 0).atZone(zone).toInstant().toEpochMilli(),
        endTimeMillis = date.plusDays(1).atTime(7, 0).atZone(zone).toInstant()
            .toEpochMilli(),
        sleepDurationMinutes = durationMinutes,
        timeInBedMinutes = durationMinutes + 30,
        sleepEfficiency = efficiency,
        deepSleepPercent = 18f,
        remSleepPercent = 22f,
        sleepScore = score,
        isCompleted = true
    )

    @Test
    fun `empty list returns null`() {
        assertThat(summarizeSessions(emptyList(), today = today, zone = zone)).isNull()
    }

    @Test
    fun `incomplete sessions are ignored`() {
        val s = sessionOn(today).copy(isCompleted = false)
        assertThat(summarizeSessions(listOf(s), today = today, zone = zone)).isNull()
    }

    @Test
    fun `averages and totals are computed`() {
        val today = this.today
        val sessions = listOf(
            sessionOn(today.minusDays(1), score = 60, durationMinutes = 360, efficiency = 80f),
            sessionOn(today, score = 80, durationMinutes = 480, efficiency = 90f)
        )
        val summary = summarizeSessions(sessions, today = today, zone = zone)!!
        assertThat(summary.nights).isEqualTo(2)
        assertThat(summary.avgScore).isEqualTo(70)
        assertThat(summary.avgDurationMinutes).isEqualTo(420)
        assertThat(summary.avgEfficiencyPercent).isEqualTo(85)
        assertThat(summary.bestScore).isEqualTo(80)
        assertThat(summary.totalSleepMinutes).isEqualTo(840)
    }

    @Test
    fun `score delta is newest minus oldest`() {
        val today = this.today
        val sessions = listOf(
            sessionOn(today.minusDays(2), score = 50),
            sessionOn(today, score = 75)
        )
        assertThat(summarizeSessions(sessions, today = today, zone = zone)!!.scoreDelta).isEqualTo(25)
    }

    @Test
    fun `consecutive days count as streak`() {
        val today = this.today
        val sessions = (0..2).map { sessionOn(today.minusDays(it.toLong())) }
        assertThat(summarizeSessions(sessions, today = today, zone = zone)!!.streakNights).isEqualTo(3)
    }

    @Test
    fun `gap breaks the streak at the newest run`() {
        val today = this.today
        val sessions = listOf(
            sessionOn(today.minusDays(10)),
            sessionOn(today.minusDays(1)),
            sessionOn(today)
        )
        assertThat(summarizeSessions(sessions, today = today, zone = zone)!!.streakNights).isEqualTo(2)
    }

    @Test
    fun `formatDurationShort never returns blank`() {
        val today = this.today
        val zone = this.zone
        fun millis(date: LocalDate) =
            date.atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        // 4 consecutive nights, the newest falls inside Rest Mode and must vanish
        // from the math instead of extending the streak to 4.
        val sessions = listOf(3, 2, 1, 0).map { daysAgo ->
            sessionOn(today.minusDays(daysAgo.toLong()))
        }
        val restSince = today.atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        val frozen = summarizeSessions(sessions, excludeSinceMillis = restSince, today = today, zone = zone)!!
        assertThat(frozen.streakNights).isEqualTo(3)
        assertThat(frozen.nights).isEqualTo(3)
    }

    @Test
    fun `single gap in summary is forgiven by grace`() {
        val today = this.today
        val sessions = listOf(
            sessionOn(today.minusDays(3)),
            sessionOn(today.minusDays(1)),
            sessionOn(today)
        )
        val summary = summarizeSessions(sessions, today = today, zone = zone)!!
        assertThat(summary.streakNights).isEqualTo(3)
        assertThat(summary.graceUsed).isEqualTo(1)
        assertThat(summary.bankedNights).isEqualTo(0)
    }

    @Test
    fun `stored duration exceeding time in bed is capped in aggregates`() {
        // F-2 retroactive: a pre-fix restored night stored 400m in a 394m bed.
        val today = this.today
        val inflated = sessionOn(today, durationMinutes = 400).copy(timeInBedMinutes = 394)
        val summary = summarizeSessions(listOf(inflated), today = today, zone = zone)!!

        assertThat(inflated.cappedDurationMinutes()).isEqualTo(394)
        assertThat(summary.avgDurationMinutes).isEqualTo(394)
        assertThat(summary.totalSleepMinutes).isEqualTo(394)
    }

    @Test
    fun `long break in summary steps down instead of zeroing`() {
        val today = this.today
        // 8-night run, 5-day gap (pool is 3), 2-night run: 2 + 8/2 = 6.
        val sessions = (0L..1L).map { sessionOn(today.minusDays(it)) } +
            (7L..14L).map { sessionOn(today.minusDays(it)) }
        val summary = summarizeSessions(sessions, today = today, zone = zone)!!
        assertThat(summary.streakNights).isEqualTo(6)
        assertThat(summary.graceUsed).isEqualTo(0)
        assertThat(summary.bankedNights).isEqualTo(4)
    }
}
