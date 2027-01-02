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
        // Wake day = [date]: the night ends on the morning of the given date.
        startTimeMillis = date.atTime(0, 0).atZone(zone).toInstant().toEpochMilli(),
        endTimeMillis = date.atTime(7, 0).atZone(zone).toInstant()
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
        val restSince = today.atTime(0, 0).atZone(zone).toInstant().toEpochMilli()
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

    @Test
    fun `nap and commute sessions are excluded from summary and period reports`() {
        val today = LocalDate.now()
        val main = sessionOn(today.minusDays(1), score = 85, durationMinutes = 480, efficiency = 92f)
        val nap = sessionOn(today, score = 0, durationMinutes = 30, efficiency = 90f)
            .copy(sessionType = dev.vic41148.somn.core.domain.model.SessionType.NAP)
        val commute = sessionOn(today, score = 20, durationMinutes = 45, efficiency = 80f)
            .copy(sessionType = dev.vic41148.somn.core.domain.model.SessionType.COMMUTE)

        val summary = summarizeSessions(listOf(main, nap, commute), today = today)!!
        assertThat(summary.nights).isEqualTo(1)
        assertThat(summary.avgDurationMinutes).isEqualTo(480)
        assertThat(summary.avgScore).isEqualTo(85)

        val period = buildPeriodReport(listOf(main, nap, commute), ReportWindow.WEEK)
        assertThat(period.nightsTracked).isEqualTo(1)
        assertThat(period.scoreTrend).containsExactly(85)
    }

    @Test
    fun `duplicate primary blocks on one wake day count once, longest wins`() {
        val today = LocalDate.now()
        val shortBlock = sessionOn(today.minusDays(1), score = 50, durationMinutes = 180)
        val longBlock = sessionOn(today.minusDays(1), score = 90, durationMinutes = 420)
        val otherNight = sessionOn(today, score = 70, durationMinutes = 360)

        val summary = summarizeSessions(listOf(shortBlock, longBlock, otherNight), today = today)!!

        assertThat(summary.nights).isEqualTo(2)
        assertThat(summary.avgDurationMinutes).isEqualTo(390)
        assertThat(summary.avgScore).isEqualTo(80)
        assertThat(summary.totalSleepMinutes).isEqualTo(780)
    }

    @Test
    fun `wake window keeps only wake days inside it and blocks future rows`() {
        val today = LocalDate.now()
        val inside = sessionOn(today.minusDays(6))
        val outside = sessionOn(today.minusDays(7))
        val future = sessionOn(today.plusDays(1))

        val summary = summarizeSessions(
            listOf(inside, outside, future),
            today = today,
            wakeWindow = today.minusDays(6)..today
        )!!

        assertThat(summary.nights).isEqualTo(1)
        assertThat(summary.avgDurationMinutes).isEqualTo(420)
    }

    @Test
    fun `rest mode nights leave duration and score averages`() {
        val today = LocalDate.now()
        val sick = sessionOn(today, score = 100, durationMinutes = 600)
        val healthy = sessionOn(today.minusDays(1), score = 60, durationMinutes = 360)

        val summary = summarizeSessions(
            listOf(healthy, sick),
            excludeSinceMillis = sick.startTimeMillis,
            today = today
        )!!

        assertThat(summary.nights).isEqualTo(1)
        assertThat(summary.avgScore).isEqualTo(60)
        assertThat(summary.avgDurationMinutes).isEqualTo(360)
    }

    @Test
    fun `diary only week has no scored sessions and no estimated efficiency`() {
        val today = LocalDate.now()
        val diary = sessionOn(today, score = 70, durationMinutes = 420, efficiency = 85f)
            .copy(
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY,
                deepSleepPercent = 0f,
                lightSleepPercent = 0f,
                remSleepPercent = 0f
            )

        val summary = summarizeSessions(listOf(diary), today = today)!!

        assertThat(summary.nights).isEqualTo(1)
        assertThat(summary.avgDurationMinutes).isEqualTo(420)
        assertThat(summary.hasScoredSessions).isFalse()
        assertThat(summary.hasEstimatedEfficiency).isFalse()
        assertThat(summary.avgScore).isEqualTo(0)
        assertThat(summary.avgEfficiencyPercent).isEqualTo(0)
    }
}
