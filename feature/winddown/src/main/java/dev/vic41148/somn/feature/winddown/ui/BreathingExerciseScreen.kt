package dev.vic41148.somn.feature.winddown.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.feature.winddown.R
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BreathingExerciseScreen(
    onBack: () -> Unit = {}
) {
    var phase by remember { mutableStateOf(0) }
    val haptic = LocalHapticFeedback.current

    // Drive circle radius directly from the 4-7-8 phases so expansion (4s), steady hold
    // (7s), and contraction (8s) stay synchronized with the prompt and haptics (F-47).
    val animatedRadius = remember { Animatable(0.5f) }

    LaunchedEffect(Unit) {
        // 4-7-8 Breathing logic
        while (true) {
            phase = 0 // 4 seconds breathe in
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            animatedRadius.animateTo(
                targetValue = 1.0f,
                animationSpec = tween(durationMillis = 4000, easing = FastOutSlowInEasing)
            )

            phase = 1 // 7 seconds hold
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            delay(7000)

            phase = 2 // 8 seconds exhale
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            animatedRadius.animateTo(
                targetValue = 0.5f,
                animationSpec = tween(durationMillis = 8000, easing = FastOutSlowInEasing)
            )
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
                text = when (phase) { 1 -> stringResource(R.string.hold); 2 -> stringResource(R.string.exhale); else -> stringResource(R.string.breathe_in) },
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(64.dp))

            val breathPrimary = MaterialTheme.colorScheme.primary
            Canvas(modifier = Modifier.size(200.dp)) {
                val breathColor = breathPrimary
                val animatedSize = animatedRadius.value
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
