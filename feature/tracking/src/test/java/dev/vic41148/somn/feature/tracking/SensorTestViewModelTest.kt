package dev.vic41148.somn.feature.tracking

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.audio.SonarCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.math.abs

/**
 * 3.9 (F12): the sensor-test screen is advisory and foreground-only. Its state
 * machine must turn raw collector flows into still/moving, mic level, and a
 * sonar verdict - and stop must really stop every source. Plain JVM: the
 * sources are fakes and no Android class is touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SensorTestViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeSources : SensorTestSources {
        override val accelMagnitude = MutableSharedFlow<Float>(extraBufferCapacity = 64)
        override val micDecibels = MutableSharedFlow<Float>(extraBufferCapacity = 64)
        override val sonarSnapshot =
            MutableSharedFlow<SonarCollector.SonarCalibrationSnapshot>(extraBufferCapacity = 64)
        override val sonarCalibration =
            MutableSharedFlow<SonarCollector.SonarCalibrationState>(extraBufferCapacity = 64)

        var started = false
        var startedWithMic = false
        var micRunning = false
        var stopped = false
        var sonarStarted = false
        var sonarStopped = false
        var lastResumeMic: Boolean? = null

        override fun start(micGranted: Boolean) {
            started = true
            startedWithMic = micGranted
            if (micGranted) micRunning = true
        }

        override fun startMic() {
            micRunning = true
        }

        override fun stopMic() {
            micRunning = false
        }

        override fun stop() {
            stopped = true
            micRunning = false
        }

        override fun startSonarProbe() {
            micRunning = false
            sonarStarted = true
        }

        override fun stopSonarProbe(resumeMic: Boolean) {
            sonarStopped = true
            lastResumeMic = resumeMic
            if (resumeMic) micRunning = true
        }
    }

    @Test
    fun accelSamplesBuildTraceAndFlipStillMoving() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = true)
        advanceUntilIdle()
        assertThat(sources.started).isTrue()

        sources.accelMagnitude.emit(0.01f)
        sources.accelMagnitude.emit(0.02f)
        advanceUntilIdle()
        assertThat(viewModel.state.value.accelTrace).hasSize(2)
        assertThat(viewModel.state.value.isMoving).isFalse()

        repeat(10) { sources.accelMagnitude.emit(0.6f) }
        advanceUntilIdle()
        assertThat(viewModel.state.value.isMoving).isTrue()
        Unit
    }

    @Test
    fun micStartsOnlyAfterPermissionGranted() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = false)
        advanceUntilIdle()
        assertThat(sources.startedWithMic).isFalse()
        assertThat(sources.micRunning).isFalse()

        // Sonar probe stays blocked without mic permission.
        viewModel.startSonarProbe()
        assertThat(sources.sonarStarted).isFalse()

        viewModel.onMicPermissionChanged(true)
        assertThat(sources.micRunning).isTrue()

        sources.micDecibels.emit(52f)
        advanceUntilIdle()
        assertThat(viewModel.state.value.micLevelDb).isEqualTo(52f)
        Unit
    }

    @Test
    fun sonarReadyWithHealthySnrVerdictsViableAndResumesMic() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = true)
        advanceUntilIdle()
        viewModel.startSonarProbe()
        assertThat(sources.sonarStarted).isTrue()
        assertThat(sources.micRunning).isFalse()
        sources.sonarSnapshot.emit(
            SonarCollector.SonarCalibrationSnapshot(
                state = SonarCollector.SonarCalibrationState.READY,
                baselineAmplitude = 0.8f,
                lastSnr = 0.9f
            )
        )
        advanceUntilIdle()

        assertThat(viewModel.state.value.sonarVerdict)
            .isEqualTo(SensorTestViewModel.SonarVerdict.VIABLE)
        assertThat(viewModel.state.value.sonarBaseline).isEqualTo(0.8f)
        assertThat(viewModel.state.value.sonarProbeSecondsLeft).isNull()
        assertThat(sources.sonarStopped).isTrue()
        assertThat(sources.lastResumeMic).isTrue()
        assertThat(sources.micRunning).isTrue()
        Unit
    }

    @Test
    fun sonarProbeWaitsPastSixtySecondsForFirstEpochSnr() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = true)
        viewModel.startSonarProbe()
        // At t=60s calibration completes with baseline > 0 and lastSnr = null.
        advanceTimeBy(60_000L)
        sources.sonarSnapshot.emit(
            SonarCollector.SonarCalibrationSnapshot(
                state = SonarCollector.SonarCalibrationState.READY,
                baselineAmplitude = 0.7f,
                lastSnr = null
            )
        )
        advanceTimeBy(10_000L)
        // Must still be probing at t=70s (first 30s epoch arrives around t=90s).
        assertThat(viewModel.state.value.sonarVerdict)
            .isEqualTo(SensorTestViewModel.SonarVerdict.PROBING)

        // First epoch arrives at t=90s with healthy SNR -> VIABLE.
        advanceTimeBy(20_000L)
        sources.sonarSnapshot.emit(
            SonarCollector.SonarCalibrationSnapshot(
                state = SonarCollector.SonarCalibrationState.READY,
                baselineAmplitude = 0.7f,
                lastSnr = 0.85f
            )
        )
        advanceUntilIdle()
        assertThat(viewModel.state.value.sonarVerdict)
            .isEqualTo(SensorTestViewModel.SonarVerdict.VIABLE)
        Unit
    }

    @Test
    fun sonarBaselineAndSnrSurviveIdleSnapshotAfterVerdictSettles() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = true)
        advanceUntilIdle()
        viewModel.startSonarProbe()
        sources.sonarSnapshot.emit(
            SonarCollector.SonarCalibrationSnapshot(
                state = SonarCollector.SonarCalibrationState.READY,
                baselineAmplitude = 0.8f,
                lastSnr = 0.9f
            )
        )
        advanceUntilIdle()
        // Simulate SonarCollector.stop() emitting its reset IDLE snapshot.
        sources.sonarSnapshot.emit(
            SonarCollector.SonarCalibrationSnapshot(
                state = SonarCollector.SonarCalibrationState.IDLE,
                baselineAmplitude = 0f,
                lastSnr = null
            )
        )
        advanceUntilIdle()

        assertThat(viewModel.state.value.sonarVerdict)
            .isEqualTo(SensorTestViewModel.SonarVerdict.VIABLE)
        assertThat(viewModel.state.value.sonarBaseline).isEqualTo(0.8f)
        assertThat(viewModel.state.value.sonarSnr).isEqualTo(0.9f)

        // Re-running the probe clears previous run metrics.
        viewModel.startSonarProbe()
        assertThat(viewModel.state.value.sonarBaseline).isEqualTo(0f)
        assertThat(viewModel.state.value.sonarSnr).isNull()
        Unit
    }

    @Test
    fun sonarLowSnrVerdictsUseAccelerometer() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = true)
        advanceUntilIdle()
        viewModel.startSonarProbe()
        sources.sonarSnapshot.emit(
            SonarCollector.SonarCalibrationSnapshot(
                state = SonarCollector.SonarCalibrationState.READY,
                baselineAmplitude = 0.8f,
                lastSnr = 0.05f
            )
        )
        advanceUntilIdle()

        assertThat(viewModel.state.value.sonarVerdict)
            .isEqualTo(SensorTestViewModel.SonarVerdict.USE_ACCELEROMETER)
        Unit
    }

    @Test
    fun stopStopsEverySource() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start(micGranted = true)
        viewModel.startSonarProbe()
        viewModel.stop()
        advanceUntilIdle()

        assertThat(sources.stopped).isTrue()
        assertThat(sources.sonarStopped).isTrue()
        assertThat(sources.lastResumeMic).isFalse()
        assertThat(viewModel.state.value.running).isFalse()
        Unit
    }

    @Test
    fun micLevelDbMatchesClassifierScale() {
        val silence = micLevelDb(ShortArray(16_000))
        val loud = micLevelDb(ShortArray(16_000) { 16_384 })

        assertThat(silence).isEqualTo(0f)
        // RMS 16384 -> 20*log10(16384) ≈ 84.3 on the classifier's scale.
        assertThat(abs(loud - 84.3f)).isLessThan(0.5f)
    }
}
