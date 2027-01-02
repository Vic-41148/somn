package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test

class ReportPeriodFilterTest {

    @Test
    fun `buildPeriodReport exposes only sessionIds inside the window and outside Rest Mode`() {
        val now = 1_750_000_000_000L
        val oldId = 1L
        val inWeekId = 2L
        val sickId = 3L
        val restSince = now - 1 * 86_400_000L
        val sessions = listOf(
            SleepSession(id = oldId, startTimeMillis = now - 40 * 86_400_000L, endTimeMillis = now - 40 * 86_400_000L + 28_800_000L, sleepDurationMinutes = 480, isCompleted = true),
            SleepSession(id = inWeekId, startTimeMillis = now - 3 * 86_400_000L, endTimeMillis = now - 3 * 86_400_000L + 28_800_000L, sleepDurationMinutes = 480, isCompleted = true),
            SleepSession(id = sickId, startTimeMillis = now - 12 * 3600_000L, endTimeMillis = now - 4 * 3600_000L, sleepDurationMinutes = 480, isCompleted = true)
        )

        val report = buildPeriodReport(
            sessions = sessions,
            window = ReportWindow.WEEK,
            excludeSinceMillis = restSince,
            nowMillis = now
        )
        assertThat(report.sessionIds).containsExactly(inWeekId)
    }

    @Test
    fun `night starting before midnight and waking on firstDay is inside the week`() {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val firstDay = today.minusDays(6)
        val nowMillis = today.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val nightId = 7L
        val night = SleepSession(
            id = nightId,
            startTimeMillis = firstDay.minusDays(1).atTime(23, 0).atZone(zone).toInstant().toEpochMilli(),
            endTimeMillis = firstDay.atTime(7, 0).atZone(zone).toInstant().toEpochMilli(),
            sleepDurationMinutes = 480,
            isCompleted = true
        )

        val report = buildPeriodReport(
            sessions = listOf(night),
            window = ReportWindow.WEEK,
            nowMillis = nowMillis
        )

        assertThat(report.sessionIds).containsExactly(nightId)
        assertThat(report.nightsTracked).isEqualTo(1)
    }

    @Test
    fun `duplicate wake day exposes only the longest session id`() {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val nowMillis = today.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val shortId = 11L
        val longId = 12L
        val shortBlock = SleepSession(
            id = shortId,
            startTimeMillis = today.minusDays(1).atTime(23, 0).atZone(zone).toInstant().toEpochMilli(),
            endTimeMillis = today.atTime(7, 0).atZone(zone).toInstant().toEpochMilli(),
            sleepDurationMinutes = 180,
            isCompleted = true
        )
        val longBlock = shortBlock.copy(
            id = longId,
            sleepDurationMinutes = 420,
            sleepScore = 90
        )

        val report = buildPeriodReport(
            sessions = listOf(shortBlock, longBlock),
            window = ReportWindow.WEEK,
            nowMillis = nowMillis
        )

        assertThat(report.sessionIds).containsExactly(longId)
        assertThat(report.nightsTracked).isEqualTo(1)
        assertThat(report.calibration).isEqualTo("1/7 nights")
    }
}
