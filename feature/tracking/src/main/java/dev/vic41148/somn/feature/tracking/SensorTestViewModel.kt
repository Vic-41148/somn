package dev.vic41148.somn.feature.tracking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.vic41148.somn.core.audio.SonarCollector
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 3.9 (F12): foreground sensor placement check state. Advisory only - nothing
 * is recorded, saved, or uploaded; collectors run while this ViewModel's
 * screen is open and stop with it ([stop] from onDispose, plus [onCleared]).
 */
@HiltViewModel
class SensorTestViewModel @Inject constructor(
    private val sources: SensorTestSources
) : ViewModel() {

    enum class SonarVerdict { PROBING, VIABLE, USE_ACCELEROMETER }

    data class UiState(
        val accelTrace: List<Float> = emptyList(),
        val isMoving: Boolean = false,
        val micLevelDb: Float? = null,
        val sonarState: SonarCollector.SonarCalibrationState =
            SonarCollector.SonarCalibrationState.IDLE,
        val sonarBaseline: Float = 0f,
        val sonarSnr: Float? = null,
        val sonarVerdict: SonarVerdict? = null,
        val sonarProbeSecondsLeft: Int? = null,
        val running: Boolean = false
    )

    private companion object {
        const val TRACE_MAX_SAMPLES = 120
        const val TRACE_WINDOW_SAMPLES = 10

        /** Matches ClassifySleepStageUseCase's awake magnitude threshold. */
        const val MOVING_MEAN_THRESHOLD = 0.15f

        /** Classifier loud threshold; the mic bar draws its line here. */
        const val MIC_LOUD_THRESHOLD_DB = 45f

        /** 60s SonarCollector calibration + 30s first epoch + 5s margin. */
        const val SONAR_PROBE_SECONDS = 95
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var accelJob: Job? = null
    private var micJob: Job? = null
    private var sonarJob: Job? = null
    private var countdownJob: Job? = null
    private var micGranted: Boolean = false
    private var probingSonar: Boolean = false

    fun start(micGranted: Boolean = true) {
        this.micGranted = micGranted
        if (_state.value.running) return
        sources.start(micGranted = micGranted)
        _state.update { it.copy(running = true) }
        accelJob = viewModelScope.launch {
            sources.accelMagnitude.collect { sample ->
                _state.update { current ->
                    val trace = (current.accelTrace + sample).takeLast(TRACE_MAX_SAMPLES)
                    current.copy(
                        accelTrace = trace,
                        isMoving = isMovingTrace(trace)
                    )
                }
            }
        }
        micJob = viewModelScope.launch {
            sources.micDecibels.collect { db ->
                _state.update { it.copy(micLevelDb = db) }
            }
        }
        sonarJob = viewModelScope.launch {
            sources.sonarSnapshot.collect { snapshot ->
                var settled = false
                _state.update { current ->
                    val nextVerdict = sonarVerdictFor(current.sonarVerdict, snapshot)
                    if (probingSonar && (
                            nextVerdict == SonarVerdict.VIABLE ||
                            nextVerdict == SonarVerdict.USE_ACCELEROMETER
                        )
                    ) {
                        settled = true
                    }
                    val preserveSettledMetrics =
                        snapshot.state == SonarCollector.SonarCalibrationState.IDLE &&
                            (nextVerdict == SonarVerdict.VIABLE ||
                                nextVerdict == SonarVerdict.USE_ACCELEROMETER)
                    current.copy(
                        sonarState = snapshot.state,
                        sonarBaseline = if (preserveSettledMetrics) {
                            current.sonarBaseline
                        } else {
                            snapshot.baselineAmplitude
                        },
                        sonarSnr = if (preserveSettledMetrics) {
                            current.sonarSnr
                        } else {
                            snapshot.lastSnr
                        },
                        sonarVerdict = nextVerdict,
                        sonarProbeSecondsLeft = if (settled) null else current.sonarProbeSecondsLeft
                    )
                }
                if (settled) {
                    probingSonar = false
                    countdownJob?.cancel()
                    countdownJob = null
                    sources.stopSonarProbe(resumeMic = this@SensorTestViewModel.micGranted)
                }
            }
        }
    }

    fun onMicPermissionChanged(granted: Boolean) {
        micGranted = granted
        if (!_state.value.running) return
        if (granted) {
            if (!probingSonar) {
                sources.startMic()
            }
        } else {
            sources.stopMic()
            _state.update { it.copy(micLevelDb = null) }
        }
    }

    fun startSonarProbe() {
        if (!micGranted) return
        probingSonar = true
        sources.startSonarProbe()
        countdownJob?.cancel()
        _state.update {
            it.copy(
                sonarBaseline = 0f,
                sonarSnr = null,
                sonarVerdict = SonarVerdict.PROBING,
                sonarProbeSecondsLeft = SONAR_PROBE_SECONDS
            )
        }
        countdownJob = viewModelScope.launch {
            var remaining = SONAR_PROBE_SECONDS
            while (remaining > 0) {
                delay(1_000L)
                remaining--
                _state.update { current ->
                    // Once a verdict lands (epoch SNR), the countdown has served
                    // its purpose and the live numbers stay on screen instead.
                    if (current.sonarVerdict == SonarVerdict.PROBING) {
                        current.copy(sonarProbeSecondsLeft = remaining)
                    } else {
                        current.copy(sonarProbeSecondsLeft = null)
                    }
                }
            }
            var timedOut = false
            _state.update { current ->
                if (current.sonarVerdict == SonarVerdict.PROBING) {
                    timedOut = true
                    // Calibration + first epoch window finished without a usable verdict:
                    // no tone heard back means sonar will not work in this room tonight.
                    current.copy(
                        sonarProbeSecondsLeft = null,
                        sonarVerdict = SonarVerdict.USE_ACCELEROMETER
                    )
                } else {
                    current.copy(sonarProbeSecondsLeft = null)
                }
            }
            if (timedOut) {
                probingSonar = false
                sources.stopSonarProbe(resumeMic = micGranted)
            }
        }
    }

    fun stop() {
        probingSonar = false
        accelJob?.cancel()
        micJob?.cancel()
        sonarJob?.cancel()
        countdownJob?.cancel()
        accelJob = null
        micJob = null
        sonarJob = null
        countdownJob = null
        sources.stop()
        sources.stopSonarProbe(resumeMic = false)
        _state.update { it.copy(running = false, sonarProbeSecondsLeft = null) }
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }

    /** Moving when the recent trace mean clears the classifier's awake threshold. */
    internal fun isMovingTrace(trace: List<Float>): Boolean {
        if (trace.isEmpty()) return false
        val window = trace.takeLast(TRACE_WINDOW_SAMPLES)
        return window.average().toFloat() >= MOVING_MEAN_THRESHOLD
    }

    /**
     * Verdict from a calibration snapshot. READY with a healthy epoch SNR is
     * viable; READY with a dead recording path (no baseline, or SNR under the
     * collector threshold) falls back to accelerometer advice. A settled
     * verdict only changes on a fresh snapshot that contradicts it with data.
     */
    internal fun sonarVerdictFor(
        current: SonarVerdict?,
        snapshot: SonarCollector.SonarCalibrationSnapshot
    ): SonarVerdict? {
        if (snapshot.state != SonarCollector.SonarCalibrationState.READY) {
            return current?.takeIf { it != SonarVerdict.PROBING } ?: SonarVerdict.PROBING
                .takeIf { current != null }
        }
        val snr = snapshot.lastSnr
        return when {
            snr != null && snr >= SonarCollector.SNR_THRESHOLD -> SonarVerdict.VIABLE
            snr != null -> SonarVerdict.USE_ACCELEROMETER
            snapshot.baselineAmplitude <= 0f -> SonarVerdict.USE_ACCELEROMETER
            // Calibrated and heard, first epoch still pending: stay probing.
            else -> current ?: SonarVerdict.PROBING
        }
    }
}
