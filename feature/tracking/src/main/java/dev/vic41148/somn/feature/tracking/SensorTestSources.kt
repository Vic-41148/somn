package dev.vic41148.somn.feature.tracking

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.audio.AudioCollector
import dev.vic41148.somn.core.audio.SonarCollector
import dev.vic41148.somn.core.audio.sensor.AccelerometerCollector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Singleton
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 3.9 (F12): the live sensor streams behind the foreground Sensor Test screen,
 * behind an interface so the ViewModel state machine runs against fakes in
 * unit tests. Nothing here starts a foreground service - collectors run only
 * while the screen is open, and the screen stops them on dispose.
 */
interface SensorTestSources {
    /** Per-sample accelerometer magnitude deviation from the resting baseline. */
    val accelMagnitude: Flow<Float>

    /** Per-buffer microphone level in the classifier's dB scale. */
    val micDecibels: Flow<Float>

    val sonarSnapshot: Flow<SonarCollector.SonarCalibrationSnapshot>
    val sonarCalibration: Flow<SonarCollector.SonarCalibrationState>

    fun start(micGranted: Boolean = true)
    fun startMic()
    fun stopMic()
    fun stop()
    fun startSonarProbe()
    fun stopSonarProbe(resumeMic: Boolean = false)
}

/** Production sources: the real collectors, started only for the screen's lifetime. */
class CollectorSensorTestSources(context: Context) : SensorTestSources {

    private val accelerometerCollector = AccelerometerCollector(context)
    private val audioCollector = AudioCollector(context)
    private val sonarCollector = SonarCollector(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var micCollectJob: Job? = null

    override val accelMagnitude: Flow<Float> = accelerometerCollector.magnitudeFlow
    override val micDecibels: Flow<Float> = audioCollector.audioFlow.map { micLevelDb(it) }
    override val sonarSnapshot: Flow<SonarCollector.SonarCalibrationSnapshot> =
        sonarCollector.calibrationSnapshot
    override val sonarCalibration: Flow<SonarCollector.SonarCalibrationState> =
        sonarCollector.calibrationFlow

    override fun start(micGranted: Boolean) {
        accelerometerCollector.start()
        if (micGranted) {
            startMic()
        }
    }

    override fun startMic() {
        if (micCollectJob?.isActive == true) return
        audioCollector.start()
        micCollectJob = scope.launch {
            audioCollector.collectLoop()
        }
    }

    override fun stopMic() {
        micCollectJob?.cancel()
        micCollectJob = null
        audioCollector.stop()
    }

    override fun stop() {
        stopMic()
        accelerometerCollector.stop()
        sonarCollector.stop()
    }

    override fun startSonarProbe() {
        // Release the mic before starting sonar so two AudioRecord instances do not fight over MIC.
        stopMic()
        sonarCollector.start()
    }

    override fun stopSonarProbe(resumeMic: Boolean) {
        sonarCollector.stop()
        if (resumeMic) {
            startMic()
        }
    }
}

/**
 * RMS level on the same scale AudioEventClassifier uses (20*log10 of RMS over
 * 16-bit PCM), so the screen's threshold line means what tracking will see.
 * Silence reads 0.
 */
fun micLevelDb(buffer: ShortArray): Float {
    if (buffer.isEmpty()) return 0f
    var sumSquare = 0.0
    for (sample in buffer) {
        val value = sample.toDouble()
        sumSquare += value * value
    }
    val rms = sqrt(sumSquare / buffer.size)
    return if (rms <= 0.0) 0f else (20 * log10(rms)).toFloat()
}

@Module
@InstallIn(SingletonComponent::class)
object SensorTestModule {

    @Provides
    @Singleton
    fun provideSensorTestSources(
        @ApplicationContext context: Context
    ): SensorTestSources = CollectorSensorTestSources(context)
}
