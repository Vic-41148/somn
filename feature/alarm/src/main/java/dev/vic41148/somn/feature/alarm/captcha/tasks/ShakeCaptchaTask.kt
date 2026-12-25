package dev.vic41148.somn.feature.alarm.captcha.tasks

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.feature.alarm.R
import dev.vic41148.somn.feature.alarm.captcha.CaptchaTask
import kotlin.math.sqrt

/**
 * Pure state machine for physical-shake progress (F-09).
 *
 * Real back-and-forth shaking crosses ~1g twice per oscillation cycle (every ~150-300ms).
 * Bridging short sub-threshold dips within [GRACE_WINDOW_MS] of the latest >[SHAKE_THRESHOLD_G]
 * peak lets normal shaking reach 100% in ~3 seconds, while stopping decays progress back to 0.
 */
internal class ShakeProgressTracker(
    private val thresholdG: Float = SHAKE_THRESHOLD_G,
    private val graceWindowMs: Long = GRACE_WINDOW_MS,
    private val requiredShakeMs: Long = REQUIRED_SHAKE_MS
) {
    private var lastSampleMillis: Long = 0L
    private var lastPeakMillis: Long = 0L
    private var accumulatedMs: Long = 0L

    val progress: Float
        get() = (accumulatedMs.toFloat() / requiredShakeMs.toFloat()).coerceIn(0f, 1f)

    fun reset() {
        lastSampleMillis = 0L
        lastPeakMillis = 0L
        accumulatedMs = 0L
    }

    fun onSample(x: Float, y: Float, z: Float, timestampMillis: Long): Float {
        val magnitudeG = sqrt(x * x + y * y + z * z) / GRAVITY_MPS2
        val dt = if (lastSampleMillis == 0L) {
            0L
        } else {
            (timestampMillis - lastSampleMillis).coerceIn(0L, MAX_SAMPLE_DT_MS)
        }
        lastSampleMillis = timestampMillis

        if (magnitudeG >= thresholdG) {
            lastPeakMillis = timestampMillis
            accumulatedMs = (accumulatedMs + dt).coerceAtMost(requiredShakeMs)
        } else if (lastPeakMillis > 0L && (timestampMillis - lastPeakMillis) <= graceWindowMs) {
            accumulatedMs = (accumulatedMs + dt).coerceAtMost(requiredShakeMs)
        } else {
            accumulatedMs = (accumulatedMs - dt / 2L).coerceAtLeast(0L)
        }
        return progress
    }

    companion object {
        const val GRAVITY_MPS2 = 9.81f
        const val SHAKE_THRESHOLD_G = 2.2f
        const val GRACE_WINDOW_MS = 600L
        const val REQUIRED_SHAKE_MS = 3_000L
        private const val MAX_SAMPLE_DT_MS = 250L
    }
}

class ShakeCaptchaTask : CaptchaTask {
    override val id: String = "shake"
    override val displayName: String = "Hard Shake"

    private val tracker = ShakeProgressTracker()
    private var progress by mutableStateOf(0f)
    private var isSolved by mutableStateOf(false)

    override fun isComplete(): Boolean = isSolved

    override fun reset() {
        tracker.reset()
        progress = 0f
        isSolved = false
    }

    @Composable
    override fun TaskUI(onComplete: () -> Unit) {
        val context = LocalContext.current
        val sensorManager = remember(context) {
            context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }
        val accelerometer = remember(sensorManager) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        }

        // Fail-open to math if a device lacks an accelerometer so Dismiss is never locked.
        if (sensorManager == null || accelerometer == null) {
            val fallbackMath = remember { MathCaptchaTask() }
            fallbackMath.TaskUI(onComplete = {
                isSolved = true
                onComplete()
            })
            return
        }

        DisposableEffect(sensorManager, accelerometer) {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    if (event == null || isSolved) return
                    val updated = tracker.onSample(
                        x = event.values[0],
                        y = event.values[1],
                        z = event.values[2],
                        timestampMillis = System.currentTimeMillis()
                    )
                    progress = updated
                    if (updated >= 1.0f && !isSolved) {
                        isSolved = true
                        onComplete()
                    }
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }

            sensorManager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)

            onDispose {
                sensorManager.unregisterListener(listener)
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(R.string.shake_hard),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(48.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(16.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.primaryContainer
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.done_percent, (progress * 100).toInt()),
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}
