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
}
