package dev.vic41148.somn.feature.winddown.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.feature.winddown.R
import kotlin.math.ceil

internal const val BREATH_INHALE_MS = 4_000L
internal const val BREATH_HOLD_MS = 7_000L
internal const val BREATH_EXHALE_MS = 8_000L
private const val BREATH_CYCLE_MS = BREATH_INHALE_MS + BREATH_HOLD_MS + BREATH_EXHALE_MS
private const val MIN_RADIUS_FRACTION = 0.5f
private const val MAX_RADIUS_FRACTION = 1.0f

internal data class BreathingCycleState(
    val phase: Int,
    val radiusFraction: Float,
    val secondsRemaining: Int
)

/**
 * Computes the 4-7-8 breathing phase, circle radius fraction, and whole-second countdown from
 * elapsed wall-frame time so the pacer continues running smoothly even when Android's system
 * animator duration scale is set to 0 ("Remove animations", #215).
 */
internal fun breathingStateAt(elapsedMs: Long): BreathingCycleState {
    val cycleMs = Math.floorMod(elapsedMs, BREATH_CYCLE_MS)
    val range = MAX_RADIUS_FRACTION - MIN_RADIUS_FRACTION
    return when {
        cycleMs < BREATH_INHALE_MS -> {
            val fraction = (cycleMs.toFloat() / BREATH_INHALE_MS.toFloat()).coerceIn(0f, 1f)
            val eased = FastOutSlowInEasing.transform(fraction)
            BreathingCycleState(
                phase = 0,
                radiusFraction = MIN_RADIUS_FRACTION + range * eased,
                secondsRemaining = ceil((BREATH_INHALE_MS - cycleMs) / 1000.0).toInt().coerceAtLeast(1)
            )
        }
        cycleMs < BREATH_INHALE_MS + BREATH_HOLD_MS -> {
            val holdElapsed = cycleMs - BREATH_INHALE_MS
            BreathingCycleState(
                phase = 1,
                radiusFraction = MAX_RADIUS_FRACTION,
                secondsRemaining = ceil((BREATH_HOLD_MS - holdElapsed) / 1000.0).toInt().coerceAtLeast(1)
            )
        }
        else -> {
            val exhaleElapsed = cycleMs - BREATH_INHALE_MS - BREATH_HOLD_MS
            val fraction = (exhaleElapsed.toFloat() / BREATH_EXHALE_MS.toFloat()).coerceIn(0f, 1f)
            val eased = FastOutSlowInEasing.transform(fraction)
            BreathingCycleState(
                phase = 2,
                radiusFraction = MAX_RADIUS_FRACTION - range * eased,
                secondsRemaining = ceil((BREATH_EXHALE_MS - exhaleElapsed) / 1000.0).toInt().coerceAtLeast(1)
            )
        }
    }
}

internal data class BreathingTickResult(
    val state: BreathingCycleState,
    val phaseChanged: Boolean,
    val elapsedMs: Long
)

/**
 * Pure frame-clock state controller for the 4-7-8 breathing exercise: tracks elapsed time,
 * pause/resume offset, phase-edge haptic signaling, and reset/cancel back to the initial phase.
 */
internal class BreathingSessionController {
    private var anchorNanos: Long = -1L
    private var accumulatedMs: Long = 0L
    private var lastPhase: Int = -1
    var isPaused: Boolean = false
        private set
    var isCancelled: Boolean = false
        private set
    var currentState: BreathingCycleState = breathingStateAt(0L)
        private set

    fun onFrame(frameTimeNanos: Long): BreathingTickResult {
        if (isPaused || isCancelled) {
            return BreathingTickResult(currentState, phaseChanged = false, elapsedMs = accumulatedMs)
        }
        if (anchorNanos < 0L) {
            anchorNanos = frameTimeNanos
        }
        val frameElapsedMs = ((frameTimeNanos - anchorNanos).coerceAtLeast(0L)) / 1_000_000L
        val totalMs = accumulatedMs + frameElapsedMs
        val next = breathingStateAt(totalMs)
        val changed = next.phase != lastPhase
        lastPhase = next.phase
        currentState = next
        return BreathingTickResult(next, phaseChanged = changed, elapsedMs = totalMs)
    }

    fun pause(atFrameTimeNanos: Long) {
        if (isPaused || isCancelled) return
        if (anchorNanos >= 0L) {
            accumulatedMs += ((atFrameTimeNanos - anchorNanos).coerceAtLeast(0L)) / 1_000_000L
        }
        anchorNanos = -1L
        isPaused = true
    }

    fun resume() {
        if (!isPaused || isCancelled) return
        anchorNanos = -1L
        isPaused = false
    }

    fun cancel() {
        anchorNanos = -1L
        accumulatedMs = 0L
        lastPhase = -1
        isPaused = false
        isCancelled = true
        currentState = breathingStateAt(0L)
    }

    fun reset() {
        anchorNanos = -1L
        accumulatedMs = 0L
        lastPhase = -1
        isPaused = false
        isCancelled = false
        currentState = breathingStateAt(0L)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BreathingExerciseScreen(
    onBack: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val controller = remember { BreathingSessionController() }
    var cycleState by remember { mutableStateOf(controller.currentState) }

    // Frame-clock driven 4-7-8 timing stays synchronized with prompts/haptics regardless of
    // system MotionDurationScale (#215, F-47).
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { frameTimeNanos ->
                val tick = controller.onFrame(frameTimeNanos)
                cycleState = tick.state
                if (tick.phaseChanged) {
                    val feedback = if (tick.state.phase == 1) {
                        HapticFeedbackType.TextHandleMove
                    } else {
                        HapticFeedbackType.LongPress
                    }
                    haptic.performHapticFeedback(feedback)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.breathing_exercise)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = when (cycleState.phase) {
                    1 -> stringResource(R.string.hold)
                    2 -> stringResource(R.string.exhale)
                    else -> stringResource(R.string.breathe_in)
                },
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.breathing_seconds_remaining, cycleState.secondsRemaining),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(48.dp))

            val breathPrimary = MaterialTheme.colorScheme.primary
            Canvas(modifier = Modifier.size(200.dp)) {
                val breathColor = breathPrimary
                val animatedSize = cycleState.radiusFraction
                drawCircle(
                    color = breathColor.copy(alpha = 0.3f),
                    radius = animatedSize * (size.width / 2f),
                    center = Offset(size.width / 2f, size.height / 2f)
                )
                drawCircle(
                    color = breathColor,
                    radius = animatedSize * (size.width / 2f),
                    center = Offset(size.width / 2f, size.height / 2f),
                    style = Stroke(width = 4.dp.toPx())
                )
            }
        }
    }
}
