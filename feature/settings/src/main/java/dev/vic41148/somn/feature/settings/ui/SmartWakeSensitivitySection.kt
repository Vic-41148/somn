package dev.vic41148.somn.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.audio.sensor.AccelerometerCollector
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.SmartAlarmUseCase
import dev.vic41148.somn.feature.settings.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 3.10: Smart-wake sensitivity floor (0.00..0.20 m/s^2 in 0.01 steps + 5 presets)
 * with a live movement test simulating both production smart-wake paths:
 * - sustained movement: 30s epoch mean/stage from [AccelerometerCollector.epochFlow];
 * - sharp motion: debounced lift/motion sample from [AccelerometerCollector.liftEvents]
 *   (whose own 1.5 m/s^2 sharp-motion gate stays separate).
 *
 * The instant (~3s) line alone looked ~10x more sensitive than overnight
 * tracking (#210): a short tap fills a 30-sample window but is diluted tenfold
 * in the real 300-sample epoch mean. The test therefore also shows a rolling
 * 30s window ([RollingMovementWindow] over [TRACKING_EPOCH_SAMPLES]) so users
 * see the tracking-epoch equivalent live instead of waiting for [epochFlow].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SmartWakeSensitivitySection(
    threshold: Float,
    onThresholdChange: (Float) -> Unit
) {
    val clamped = threshold.coerceIn(0f, SmartAlarmUseCase.MAX_MIN_MAGNITUDE)
    val presets = listOf(
        SmartAlarmUseCase.PRESET_ANY to stringResource(R.string.smart_wake_preset_any),
        SmartAlarmUseCase.PRESET_MINOR to stringResource(R.string.smart_wake_preset_minor),
        SmartAlarmUseCase.PRESET_TURN to stringResource(R.string.smart_wake_preset_turn),
        SmartAlarmUseCase.PRESET_STRONG to stringResource(R.string.smart_wake_preset_strong),
        SmartAlarmUseCase.PRESET_SUSTAINED to stringResource(R.string.smart_wake_preset_sustained)
    )

    SettingSection(title = stringResource(R.string.smart_wake_sensitivity_title)) {
        Text(
            text = if (clamped <= 0f) {
                stringResource(R.string.smart_wake_min_any)
            } else {
                stringResource(
                    R.string.smart_wake_min_value,
                    String.format(Locale.US, "%.2f", clamped)
                )
            },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.smart_wake_sensitivity_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            presets.forEach { (value, label) ->
                FilterChip(
                    selected = abs(clamped - value) < 0.005f,
                    onClick = { onThresholdChange(value) },
                    label = { Text(label) }
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Slider(
            value = clamped,
            onValueChange = { raw ->
                val snapped = (raw * 100f).roundToInt() / 100f
                onThresholdChange(snapped.coerceIn(0f, SmartAlarmUseCase.MAX_MIN_MAGNITUDE))
            },
            valueRange = 0f..SmartAlarmUseCase.MAX_MIN_MAGNITUDE,
            steps = 19,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))
        SmartWakeMovementTest(threshold = clamped)
    }
}

@Composable
private fun SmartWakeMovementTest(threshold: Float) {
    val context = LocalContext.current
    val collector = remember(context.applicationContext) {
        AccelerometerCollector(context.applicationContext)
    }
    var testing by remember { mutableStateOf(false) }
    var liveMean by remember { mutableFloatStateOf(0f) }
    var liveStage by remember { mutableStateOf(SleepStage.DEEP) }
    var rollingMean by remember { mutableFloatStateOf(0f) }
    var rollingStage by remember { mutableStateOf(SleepStage.DEEP) }
    var rollingFill by remember { mutableFloatStateOf(0f) }
    var rollingFull by remember { mutableStateOf(false) }
    var epochStage by remember { mutableStateOf<SleepStage?>(null) }
    var epochMean by remember { mutableFloatStateOf(0f) }
    var motionMagnitude by remember { mutableStateOf<Float?>(null) }

    DisposableEffect(testing) {
        if (testing) collector.start()
        onDispose { collector.stop() }
    }

    if (testing) {
        val window = remember { mutableListOf<Float>() }
        val rollingWindow = remember { RollingMovementWindow(TRACKING_EPOCH_SAMPLES) }
        val classify = remember { ClassifySleepStageUseCase() }
        LaunchedEffect(testing) {
            window.clear()
            rollingWindow.reset()
            liveMean = 0f
            liveStage = SleepStage.DEEP
            rollingMean = 0f
            rollingStage = SleepStage.DEEP
            rollingFill = 0f
            rollingFull = false
            epochStage = null
            epochMean = 0f
            motionMagnitude = null
            var lastMotionMs = 0L
            coroutineScope {
                launch {
                    collector.magnitudeFlow.collect { sample ->
                        window.add(sample)
                        if (window.size > TEST_WINDOW_SAMPLES) window.removeAt(0)
                        val mean = window.average().toFloat()
                        val variance = window.map { (it - mean) * (it - mean) }.average().toFloat()
                        liveMean = mean
                        liveStage = classify(mean, sqrt(variance.toDouble()).toFloat())
                        rollingWindow.add(sample)
                        rollingMean = rollingWindow.mean()
                        rollingStage = classify(rollingMean, rollingWindow.populationStdDev())
                        rollingFill = rollingWindow.fillFraction
                        rollingFull = rollingWindow.isFull
                    }
                }
                launch {
                    collector.epochFlow.collect { epoch ->
                        epochMean = epoch.movementMagnitude
                        epochStage = classify(epoch.movementMagnitude, epoch.movementVariability)
                    }
                }
                launch {
                    collector.liftEvents.collect { event ->
                        val isLift = event.type == AccelerometerCollector.LiftEventType.PHONE_LIFTED
                        val isMotion = event.type == AccelerometerCollector.LiftEventType.SIGNIFICANT_MOTION
                        if (!isLift && !isMotion) return@collect
                        if (isMotion && event.timestampMillis - lastMotionMs < MOTION_DEBOUNCE_MS) {
                            return@collect
                        }
                        if (isMotion) lastMotionMs = event.timestampMillis
                        motionMagnitude = event.movementMagnitude.coerceAtLeast(1.5f)
                    }
                }
            }
        }
    }

    val smartAlarm = remember { SmartAlarmUseCase() }
    val alarmTime = 60_000L * 60L
    val insideWindow = alarmTime - 10 * 60_000L
    val epochWouldWake = epochStage?.let {
        smartAlarm.shouldWakeEarly(insideWindow, alarmTime, 30, it, epochMean, threshold)
    } ?: false
    val rollingWouldWake = rollingFull &&
        smartAlarm.shouldWakeEarly(insideWindow, alarmTime, 30, rollingStage, rollingMean, threshold)
    val motionWouldWake = motionMagnitude?.let {
        smartAlarm.shouldWakeEarly(insideWindow, alarmTime, 30, SleepStage.AWAKE, it, threshold)
    } ?: false

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { testing = !testing }) {
                Text(
                    stringResource(
                        if (testing) R.string.smart_wake_test_stop else R.string.smart_wake_test_start
                    )
                )
            }
        }
        if (testing) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(
                    R.string.smart_wake_test_live,
                    String.format(Locale.US, "%.2f", liveMean),
                    liveStage.name.lowercase(Locale.US)
                ),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = when {
                    !rollingFull -> stringResource(
                        R.string.smart_wake_test_rolling_waiting,
                        String.format(Locale.US, "%.0f", rollingFill * 100f)
                    )
                    rollingWouldWake -> stringResource(
                        R.string.smart_wake_test_rolling_wake,
                        String.format(Locale.US, "%.2f", rollingMean)
                    )
                    else -> stringResource(
                        R.string.smart_wake_test_rolling_hold,
                        String.format(Locale.US, "%.2f", rollingMean)
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
            Text(
                text = if (epochStage == null) {
                    stringResource(R.string.smart_wake_test_epoch_waiting)
                } else {
                    stringResource(
                        if (epochWouldWake) R.string.smart_wake_test_epoch_wake
                        else R.string.smart_wake_test_epoch_hold,
                        String.format(Locale.US, "%.2f", epochMean)
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
            Text(
                text = if (motionMagnitude == null) {
                    stringResource(R.string.smart_wake_test_motion_waiting)
                } else {
                    stringResource(
                        if (motionWouldWake) R.string.smart_wake_test_motion_wake
                        else R.string.smart_wake_test_motion_hold,
                        String.format(Locale.US, "%.2f", motionMagnitude)
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

private const val TEST_WINDOW_SAMPLES = 30
private const val MOTION_DEBOUNCE_MS = 30_000L

/** Samples in one real tracking epoch: 30 s at the collector's 10 Hz rate. */
internal const val TRACKING_EPOCH_SAMPLES = 300

/**
 * Fixed-size rolling window over per-sample movement deviations, mirroring how
 * [AccelerometerCollector] averages one 30 s epoch. Pure JVM so the window math
 * is unit-testable without a device; oldest samples drop out once full.
 */
internal class RollingMovementWindow(private val maxSamples: Int) {

    init {
        require(maxSamples > 0) { "maxSamples must be positive" }
    }

    private val samples = ArrayDeque<Float>()

    val size: Int get() = samples.size

    val isFull: Boolean get() = samples.size >= maxSamples

    val fillFraction: Float get() = samples.size.toFloat() / maxSamples

    fun add(sample: Float) {
        samples.addLast(sample)
        while (samples.size > maxSamples) samples.removeFirst()
    }

    fun reset() {
        samples.clear()
    }

    fun mean(): Float = if (samples.isEmpty()) 0f else samples.average().toFloat()

    /** Population standard deviation, matching the collector's epoch variability. */
    fun populationStdDev(): Float {
        if (samples.isEmpty()) return 0f
        val mean = mean()
        val variance = samples.map { (it - mean) * (it - mean) }.average().toFloat()
        return sqrt(variance.toDouble()).toFloat()
    }
}
