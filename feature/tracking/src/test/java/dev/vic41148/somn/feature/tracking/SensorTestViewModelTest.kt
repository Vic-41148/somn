package dev.vic41148.somn.feature.tracking

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.audio.SonarCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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
        var stopped = false
        var sonarStarted = false
        var sonarStopped = false

        override fun start() {
            started = true
        }

        override fun stop() {
            stopped = true
        }

        override fun startSonarProbe() {
            sonarStarted = true
        }

        override fun stopSonarProbe() {
            sonarStopped = true
        }
    }

    @Test
    fun accelSamplesBuildTraceAndFlipStillMoving() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start()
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
    fun micSamplesUpdateLevel() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start()
        advanceUntilIdle()
        sources.micDecibels.emit(52f)
        advanceUntilIdle()

        assertThat(viewModel.state.value.micLevelDb).isEqualTo(52f)
        Unit
    }

    @Test
    fun sonarReadyWithHealthySnrVerdictsViable() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start()
        advanceUntilIdle()
        viewModel.startSonarProbe()
        assertThat(sources.sonarStarted).isTrue()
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
        Unit
    }

    @Test
    fun sonarLowSnrVerdictsUseAccelerometer() = runTest(dispatcher) {
        val sources = FakeSources()
        val viewModel = SensorTestViewModel(sources)

        viewModel.start()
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

        viewModel.start()
        viewModel.startSonarProbe()
        viewModel.stop()
        advanceUntilIdle()

        assertThat(sources.stopped).isTrue()
        assertThat(sources.sonarStopped).isTrue()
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
