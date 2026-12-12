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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Smart-wake sensitivity: the minimum movement magnitude that can trigger an early wake,
 * with a live shake test so the user can feel where the threshold sits right now.
 *
 * Production smart wake can fire through two paths, and the test simulates both with the
 * collector's own flows so its verdicts match tracking exactly:
 * - sustained movement: the 30s epoch mean/stage from [AccelerometerCollector.epochFlow]
 *   (the same [EpochData] the service classifies), checked against the threshold;
 * - sharp movement: a debounced significant-motion/phone-lift sample from
 *   [AccelerometerCollector.liftEvents], checked as AWAKE at the sample's deviation.
 *
 * The headline number is a ~3s rolling mean for live feel only; it is not itself a
 * production quantity and never decides the verdict.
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
            text = "How hard the bed has to move before smart wake counts it, applied to " +
                "sustained movement (30s average) and to sharp motion spikes. At the " +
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
    // Live 3s rolling display only (never decides wake).
    var liveMean by remember { mutableFloatStateOf(0f) }
    var liveStage by remember { mutableStateOf(SleepStage.DEEP) }
    // Production path 1: last completed 30s epoch (stage + mean magnitude).
    var epochStage by remember { mutableStateOf<SleepStage?>(null) }
    var epochMean by remember { mutableFloatStateOf(0f) }
    // Production path 2: last debounced sharp-motion/lift sample magnitude.
    var motionMagnitude by remember { mutableStateOf<Float?>(null) }

    DisposableEffect(testing) {
        if (testing) collector.start()
        onDispose { collector.stop() }
    }

    if (testing) {
        val window = remember { mutableListOf<Float>() }
        val classify = remember { ClassifySleepStageUseCase() }
        LaunchedEffect(testing) {
            window.clear()
            liveMean = 0f
            liveStage = SleepStage.DEEP
            epochStage = null
            epochMean = 0f
            motionMagnitude = null
            var lastMotionMillis = 0L
            coroutineScope {
                launch {
                    collector.deviationFlow.collect { deviation ->
                        window.add(deviation)
                        while (window.size > TEST_WINDOW_SAMPLES) window.removeAt(0)
                        val mean = window.average().toFloat()
                        val variance = window.map { (it - mean) * (it - mean) }.average().toFloat()
                        liveMean = mean
                        liveStage = classify(mean, sqrt(variance.toDouble()).toFloat())
                    }
                }
                launch {
                    collector.epochFlow.collect { epoch ->
                        epochStage = classify(epoch.movementMagnitude, epoch.movementVariability)
                        epochMean = epoch.movementMagnitude
                    }
                }
                launch {
                    collector.liftEvents.collect { event ->
                        val isLift = event.type == AccelerometerCollector.LiftEventType.PHONE_LIFTED
                        val isMotion = event.type == AccelerometerCollector.LiftEventType.SIGNIFICANT_MOTION
                        if (!isLift && !isMotion) return@collect
                        // Mirror the service: motion inserts (and checks) are debounced to
                        // one per epoch window; lifts are not.
                        if (isMotion) {
                            if (lastMotionMillis != 0L &&
                                event.timestampMillis - lastMotionMillis < MOTION_DEBOUNCE_MS
                            ) {
                                return@collect
                            }
                            lastMotionMillis = event.timestampMillis
                        }
                        motionMagnitude = event.movementMagnitude
                    }
                }
            }
        }
    }

    // Verdicts recompute from stored production quantities, so moving the slider
    // re-evaluates both paths instantly. Synthetic alarm 1 minute out with a 30-minute
    // window keeps the verdict purely stage + threshold, as in tracking.
    val smartAlarm = remember { SmartAlarmUseCase() }
    val epochWouldWake = epochStage != null && smartAlarm.shouldWakeEarly(
        currentTimeMillis = System.currentTimeMillis(),
        alarmTimeMillis = System.currentTimeMillis() + 60_000L,
        wakeWindowMinutes = 30,
        currentStage = epochStage ?: SleepStage.DEEP,
        movementMagnitude = epochMean,
        minMovementMagnitude = threshold
    )
    val motionWouldWake = motionMagnitude != null && smartAlarm.shouldWakeEarly(
        currentTimeMillis = System.currentTimeMillis(),
        alarmTimeMillis = System.currentTimeMillis() + 60_000L,
        wakeWindowMinutes = 30,
        currentStage = SleepStage.AWAKE,
        movementMagnitude = motionMagnitude ?: 0f,
        minMovementMagnitude = threshold
    )
    val wouldWake = epochWouldWake || motionWouldWake

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { testing = !testing },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (testing) "Stop test" else "Test movement — shake the phone")
        }

        if (testing) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "%.2f m/s²".format(liveMean),
                    style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = liveStage.name.lowercase().replaceFirstChar { it.titlecase() } + " (live)",
                    style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (wouldWake) {
                    "Would wake now"
                } else {
                    "Would not wake yet"
                } + " — needs ≥ " + if (threshold <= 0f) "light movement" else "%.1f m/s²".format(threshold),
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                color = if (wouldWake) {
                    androidx.compose.material3.MaterialTheme.colorScheme.primary
                } else {
                    androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = if (wouldWake) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            Text(
                text = if (epochStage == null) {
                    "Sustained (30s): collecting first epoch…"
                } else {
                    "Sustained (30s): ${epochStage?.name?.lowercase()?.replaceFirstChar { it.titlecase() }} " +
                        "@ %.2f m/s² — %s".format(epochMean, if (epochWouldWake) "would wake" else "below threshold")
                },
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (motionMagnitude == null) {
                    "Sharp motion: none yet — shake or lift the phone"
                } else {
                    "Sharp motion: %.2f m/s² spike — %s".format(
                        motionMagnitude,
                        if (motionWouldWake) "would wake" else "below threshold"
                    )
                },
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** ~3s at the collector's requested 10Hz (actual delivery rate varies; indication only). */
private const val TEST_WINDOW_SAMPLES = 30

/** Mirrors the service's one-motion-check-per-epoch-window debounce. */
private const val MOTION_DEBOUNCE_MS = 30_000L
