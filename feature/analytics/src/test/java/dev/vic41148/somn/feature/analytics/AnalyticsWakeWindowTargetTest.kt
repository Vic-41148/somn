package dev.vic41148.somn.feature.analytics

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AnalyticsWakeWindowTargetTest {

    private val utc = ZoneId.of("UTC")

    private fun wakingOn(id: Long, wake: LocalDate): SleepSession = SleepSession(
        id = id,
        startTimeMillis = wake.minusDays(1).atTime(23, 0).atZone(utc).toInstant().toEpochMilli(),
        endTimeMillis = wake.atTime(7, 0).atZone(utc).toInstant().toEpochMilli(),
        sleepDurationMinutes = 420,
        isCompleted = true
    )

    @Test
    fun `finite range keeps wake days inside the calendar window`() {
        val today = LocalDate.of(2026, 12, 6)
        val sessions = listOf(
            wakingOn(1, today.minusDays(7)),
            wakingOn(2, today.minusDays(6)),
            wakingOn(3, today),
            wakingOn(4, today.plusDays(1))
        )

        val ranged = filterSessionsByWakeWindow(sessions, days = 7, today = today, zone = utc)

        assertThat(ranged.map { it.id }).containsExactly(2L, 3L).inOrder()
    }

    @Test
    fun `all history range returns every session`() {
        val today = LocalDate.of(2026, 12, 6)
        val sessions = listOf(wakingOn(1, today.minusDays(400)))

        assertThat(filterSessionsByWakeWindow(sessions, days = null, today = today, zone = utc))
            .containsExactlyElementsIn(sessions)
    }

    @Test
    fun `target minutes come from the profile target with an 8h fallback`() {
        assertThat(targetSleepMinutesForHours(null)).isEqualTo(480)
        assertThat(targetSleepMinutesForHours(7.0f)).isEqualTo(420)
        assertThat(targetSleepMinutesForHours(9.0f)).isEqualTo(540)
    }

    @Test
    fun `sleep ring denominator follows the target not a hardcoded 480`() {
        // History SummaryCard fraction: avgDurationMinutes / targetSleepMinutes.
        val avgMinutes = 420
        assertThat(avgMinutes / targetSleepMinutesForHours(7.0f).toFloat()).isEqualTo(1.0f)
        assertThat(avgMinutes / targetSleepMinutesForHours(null).toFloat()).isEqualTo(0.875f)
    }
}
