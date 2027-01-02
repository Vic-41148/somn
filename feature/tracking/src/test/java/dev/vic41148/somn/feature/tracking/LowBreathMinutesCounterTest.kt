package dev.vic41148.somn.feature.tracking

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.feature.tracking.service.LowBreathMinutesCounter
import org.junit.Test

class LowBreathMinutesCounterTest {

    private fun at(minute: Long, second: Long = 0L): Long = minute * 60_000L + second * 1_000L

    @Test
    fun record_countsEachLowMinuteOnce() {
        val counter = LowBreathMinutesCounter()

        counter.record(6, at(10, 5))
        counter.record(7, at(10, 45))
        counter.record(5, at(11, 0))
        counter.record(12, at(12, 30))

        assertThat(counter.minutes).isEqualTo(2)
    }

    @Test
    fun record_ignoresNormalRatesAndNullEstimates() {
        val counter = LowBreathMinutesCounter()

        counter.record(8, at(1))
        counter.record(14, at(2))
        counter.record(null, at(3))

        assertThat(counter.minutes).isEqualTo(0)
    }

    @Test
    fun reset_clearsThePreviousSessionCount() {
        val counter = LowBreathMinutesCounter()
        counter.record(4, at(9))

        counter.reset()

        assertThat(counter.minutes).isEqualTo(0)
    }
}
