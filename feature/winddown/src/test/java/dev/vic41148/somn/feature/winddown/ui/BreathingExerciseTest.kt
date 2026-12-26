package dev.vic41148.somn.feature.winddown.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BreathingExerciseTest {

    @Test
    fun breathingStateAt_interpolatesAllThreePhasesIndependentlyOfAnimatorScale() {
        val start = breathingStateAt(0L)
        assertThat(start.phase).isEqualTo(0)
        assertThat(start.radiusFraction).isWithin(0.001f).of(0.5f)
        assertThat(start.secondsRemaining).isEqualTo(4)

        val midInhale = breathingStateAt(2_000L)
        assertThat(midInhale.phase).isEqualTo(0)
        assertThat(midInhale.radiusFraction).isGreaterThan(0.55f)
        assertThat(midInhale.radiusFraction).isLessThan(0.99f)
        assertThat(midInhale.secondsRemaining).isEqualTo(2)

        val holdStart = breathingStateAt(4_000L)
        assertThat(holdStart.phase).isEqualTo(1)
        assertThat(holdStart.radiusFraction).isWithin(0.001f).of(1.0f)
        assertThat(holdStart.secondsRemaining).isEqualTo(7)

        val midExhale = breathingStateAt(15_000L)
        assertThat(midExhale.phase).isEqualTo(2)
        assertThat(midExhale.radiusFraction).isGreaterThan(0.51f)
        assertThat(midExhale.radiusFraction).isLessThan(0.95f)
        assertThat(midExhale.secondsRemaining).isEqualTo(4)

        val wrappedCycle = breathingStateAt(19_000L)
        assertThat(wrappedCycle).isEqualTo(start)
    }
}
