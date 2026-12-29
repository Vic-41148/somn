package dev.vic41148.somn.feature.tracking.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.feature.tracking.R
import org.junit.Test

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
}
