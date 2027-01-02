package dev.vic41148.somn.feature.winddown.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WindDownStateTest {

    private fun msToNanos(ms: Long): Long = ms * 1_000_000L

    @Test
    fun breathingSessionController_tracksPhasesAndSignalsHapticOnlyOnEdges() {
        val controller = BreathingSessionController()

        val t0 = controller.onFrame(msToNanos(1_000))
        assertThat(t0.state.phase).isEqualTo(0)
        assertThat(t0.phaseChanged).isTrue()
        assertThat(t0.elapsedMs).isEqualTo(0L)

        // Staying within inhale does not re-trigger haptic.
        val t1 = controller.onFrame(msToNanos(2_500))
        assertThat(t1.state.phase).isEqualTo(0)
        assertThat(t1.phaseChanged).isFalse()
        assertThat(t1.elapsedMs).isEqualTo(1_500L)

        // Entering hold triggers haptic edge.
        val t2 = controller.onFrame(msToNanos(5_000))
        assertThat(t2.state.phase).isEqualTo(1)
        assertThat(t2.phaseChanged).isTrue()
        assertThat(t2.state.secondsRemaining).isEqualTo(7)

        // Entering exhale triggers haptic edge.
        val t3 = controller.onFrame(msToNanos(12_000))
        assertThat(t3.state.phase).isEqualTo(2)
        assertThat(t3.phaseChanged).isTrue()
        assertThat(t3.state.secondsRemaining).isEqualTo(8)

        // Wrapping back to inhale triggers haptic edge.
        val t4 = controller.onFrame(msToNanos(20_000))
        assertThat(t4.state.phase).isEqualTo(0)
        assertThat(t4.phaseChanged).isTrue()
    }

    @Test
    fun breathingSessionController_pauseResumeCancelAndResetWorkCleanly() {
        val controller = BreathingSessionController()
        controller.onFrame(msToNanos(0))
        controller.onFrame(msToNanos(2_000)) // 2s into inhale

        controller.pause(msToNanos(2_500)) // 2.5s accumulated
        assertThat(controller.isPaused).isTrue()

        // Time passing while paused does not advance elapsedMs.
        val frozen = controller.onFrame(msToNanos(10_000))
        assertThat(frozen.elapsedMs).isEqualTo(2_500L)
        assertThat(frozen.phaseChanged).isFalse()

        // Resuming continues smoothly from 2.5s.
        controller.resume()
        assertThat(controller.isPaused).isFalse()
        val firstAfterResume = controller.onFrame(msToNanos(10_000))
        assertThat(firstAfterResume.elapsedMs).isEqualTo(2_500L)
        val afterHoldCross = controller.onFrame(msToNanos(11_600)) // 2.5 + 1.6 = 4.1s -> hold
        assertThat(afterHoldCross.elapsedMs).isEqualTo(4_100L)
        assertThat(afterHoldCross.state.phase).isEqualTo(1)
        assertThat(afterHoldCross.phaseChanged).isTrue()

        // Cancel resets state and halts further frame updates.
        controller.cancel()
        assertThat(controller.isCancelled).isTrue()
        assertThat(controller.currentState).isEqualTo(breathingStateAt(0L))
        assertThat(controller.onFrame(msToNanos(20_000)).elapsedMs).isEqualTo(0L)

        // Reset re-arms cleanly at phase 0.
        controller.reset()
        assertThat(controller.isCancelled).isFalse()
        assertThat(controller.isPaused).isFalse()
        val restarted = controller.onFrame(msToNanos(30_000))
        assertThat(restarted.elapsedMs).isEqualTo(0L)
        assertThat(restarted.state.phase).isEqualTo(0)
        assertThat(restarted.phaseChanged).isTrue()
    }

    @Test
    fun adhdActiveDot_cyclesAndWrapsAroundFourSteps() {
        assertThat(adhdActiveDot(0)).isEqualTo(0)
        assertThat(adhdActiveDot(1)).isEqualTo(1)
        assertThat(adhdActiveDot(2)).isEqualTo(2)
        assertThat(adhdActiveDot(3)).isEqualTo(3)
        assertThat(adhdActiveDot(4)).isEqualTo(0)
        assertThat(adhdActiveDot(9)).isEqualTo(1)
    }

    @Test
    fun cognitiveDumpState_storesDraftAndClearsOnLetItGo() {
        val empty = CognitiveDumpState()
        val drafted = empty.update("Write tomorrow's checklist")
        assertThat(drafted.text).isEqualTo("Write tomorrow's checklist")
        assertThat(drafted.clear().text).isEmpty()
    }
}
