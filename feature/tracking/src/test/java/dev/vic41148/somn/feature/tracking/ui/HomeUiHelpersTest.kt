package dev.vic41148.somn.feature.tracking.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.isNotableSound
import dev.vic41148.somn.core.domain.model.notableSoundsCount
import dev.vic41148.somn.feature.tracking.R
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.ZoneId
import java.util.Locale

class HomeUiHelpersTest {

    @Test
    fun `homeGreetingRes maps all 24 hours to the matching time-of-day greeting`() {
        for (hour in 0..23) {
            val expected = when (hour) {
                in 5..11 -> R.string.tracking_home_greeting_morning
                in 12..16 -> R.string.tracking_home_greeting_afternoon
                in 17..20 -> R.string.tracking_home_greeting_evening
                else -> R.string.tracking_home_subtitle
            }
            assertThat(homeGreetingRes(hour)).isEqualTo(expected)
        }
    }

    @Test
    fun `debtTrendIcon matches each debt trend direction`() {
        assertThat(debtTrendIcon(DebtTrend.IMPROVING)).isEqualTo(Icons.AutoMirrored.Filled.TrendingUp)
        assertThat(debtTrendIcon(DebtTrend.STABLE)).isEqualTo(Icons.AutoMirrored.Filled.TrendingFlat)
        assertThat(debtTrendIcon(DebtTrend.WORSENING)).isEqualTo(Icons.AutoMirrored.Filled.TrendingDown)
        assertThat(debtTrendIcon(DebtTrend.INSUFFICIENT_DATA))
            .isEqualTo(Icons.AutoMirrored.Filled.KeyboardArrowRight)
    }

    @Test
    fun `lastNightCardDateTitle returns null for today or yesterday and date for older nights`() {
        val utc = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 30)
        fun sessionEndingOn(date: LocalDate): SleepSession {
            val end = ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, 7, 0, 0, 0, utc)
                .toInstant().toEpochMilli()
            return SleepSession(
                startTimeMillis = end - 7 * 3_600_000L,
                endTimeMillis = end,
                sleepDurationMinutes = 420,
                isCompleted = true,
                timezoneId = "UTC"
            )
        }

        assertThat(lastNightCardDateTitle(sessionEndingOn(today), today, Locale.US)).isNull()
        assertThat(lastNightCardDateTitle(sessionEndingOn(today.minusDays(1)), today, Locale.US)).isNull()
        assertThat(lastNightCardDateTitle(sessionEndingOn(today.minusDays(4)), today, Locale.US))
            .isEqualTo("Sat, Dec 26")
    }

    @Test
    fun `notableSoundsCount excludes ambient, device noise, movement, and excluded rows`() {
        val events = listOf(
            AudioEvent(sessionId = 1L, timestampMillis = 1L, durationSeconds = 2, type = AudioEventType.SNORE, intensityDecibels = 60),
            AudioEvent(sessionId = 1L, timestampMillis = 2L, durationSeconds = 2, type = AudioEventType.TALK, intensityDecibels = 55),
            AudioEvent(sessionId = 1L, timestampMillis = 3L, durationSeconds = 2, type = AudioEventType.COUGH, intensityDecibels = 58, excludedFromStats = true),
            AudioEvent(sessionId = 1L, timestampMillis = 4L, durationSeconds = 2, type = AudioEventType.AMBIENT, intensityDecibels = 42),
            AudioEvent(sessionId = 1L, timestampMillis = 5L, durationSeconds = 2, type = AudioEventType.DEVICE_NOISE, intensityDecibels = 40),
            AudioEvent(sessionId = 1L, timestampMillis = 6L, durationSeconds = 2, type = AudioEventType.MOVEMENT, intensityDecibels = 45)
        )
        assertThat(events[0].isNotableSound()).isTrue()
        assertThat(events[2].isNotableSound()).isFalse()
        assertThat(events[3].isNotableSound()).isFalse()
        assertThat(events.notableSoundsCount()).isEqualTo(2)
    }
}
