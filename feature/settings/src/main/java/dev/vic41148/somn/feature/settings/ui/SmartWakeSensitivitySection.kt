package dev.vic41148.somn.feature.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.audio.sensor.AccelerometerCollector
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.SmartAlarmUseCase
import kotlin.math.sqrt

/**
 * Smart-wake sensitivity: the minimum movement magnitude that can trigger an early wake,
 * with a live shake test so the user can feel where the threshold sits right now.
 *
 * The test streams raw per-sample deviations from [AccelerometerCollector], keeps a ~3s
 * rolling window, classifies it with the same [ClassifySleepStageUseCase] the tracking
 * service uses, and evaluates the real [SmartAlarmUseCase] rule (inside a synthetic
 * 30-minute window) so "would wake now" means exactly what tracking would decide.
 */
@Composable
internal fun SmartWakeSensitivitySection(
    threshold: Float,
    onThresholdChange: (Float) -> Unit
) {
    SettingSection(title = "Smart Wake Sensitivity") {
        Text(
            text = "Minimum movement to wake early: " + if (threshold <= 0f) {
                "any light movement"
            } else {
                "%.1f m/s²".format(threshold)
            },
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "How hard the bed has to move before smart wake counts it. At the " +
                "minimum, any light-sleep movement can trigger it (the original behavior).",
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Slider(
            value = threshold,
            onValueChange = onThresholdChange,
            valueRange = 0f..2f,
            steps = 19,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))
        SmartWakeMovementTest(threshold = threshold)
    }
}

@Composable
private fun SmartWakeMovementTest(threshold: Float) {
    val context = LocalContext.current
    val collector = remember(context.applicationContext) {
        AccelerometerCollector(context.applicationContext)
    }
    var testing by remember { mutableStateOf(false) }
    var meanMagnitude by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf(SleepStage.DEEP) }

    DisposableEffect(testing) {
        if (testing) collector.start()
        onDispose { collector.stop() }
    }

    if (testing) {
        val window = remember { mutableListOf<Float>() }
        val classify = remember { ClassifySleepStageUseCase() }
        LaunchedEffect(testing) {
            collector.deviationFlow.collect { deviation ->
                window.add(deviation)
                while (window.size > TEST_WINDOW_SAMPLES) window.removeAt(0)
                val mean = window.average().toFloat()
                val variance = window.map { (it - mean) * (it - mean) }.average().toFloat()
                meanMagnitude = mean
                stage = classify(mean, sqrt(variance.toDouble()).toFloat())
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { testing = !testing },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (testing) "Stop test" else "Test movement — shake the phone")
        }

        if (testing) {
            Spacer(modifier = Modifier.height(12.dp))
            val wouldWake = remember(stage, meanMagnitude, threshold) {
                SmartAlarmUseCase().shouldWakeEarly(
                    currentTimeMillis = System.currentTimeMillis(),
                    // Synthetic alarm 1 minute out with a 30-minute window: inside the
                    // window, so the verdict is purely stage + threshold.
                    alarmTimeMillis = System.currentTimeMillis() + 60_000L,
                    wakeWindowMinutes = 30,
                    currentStage = stage,
                    movementMagnitude = meanMagnitude,
                    minMovementMagnitude = threshold
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "%.2f m/s²".format(meanMagnitude),
                    style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stage.name.lowercase().replaceFirstChar { it.titlecase() },
                    style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (wouldWake) {
                    "Would wake now at this movement level"
                } else {
                    "Too still — needs ≥ " + if (threshold <= 0f) "light movement" else "%.1f m/s²".format(threshold)
                },
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                color = if (wouldWake) {
                    androidx.compose.material3.MaterialTheme.colorScheme.primary
                } else {
                    androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = if (wouldWake) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
    }
}

/** ~3s at the collector's requested 10Hz (actual delivery rate varies; indication only). */
private const val TEST_WINDOW_SAMPLES = 30
