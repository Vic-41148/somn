package dev.vic41148.somn.feature.tracking.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.audio.SonarCollector
import dev.vic41148.somn.core.domain.model.SONAR_FEATURE_ENABLED
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.feature.tracking.R
import dev.vic41148.somn.feature.tracking.SensorTestViewModel
import java.util.Locale

/**
 * 3.9 (F12): foreground placement check - live accelerometer trace, microphone
 * level against the tracking threshold, and the 60-second sonar eligibility
 * probe. Advisory only: nothing starts a service and nothing is saved; every
 * collector stops with the screen (DisposableEffect + ViewModel onCleared).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensorTestScreen(
    onBack: () -> Unit = {},
    viewModel: SensorTestViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()

    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        viewModel.onMicPermissionChanged(granted)
    }

    DisposableEffect(Unit) {
        viewModel.start(micGranted = micGranted)
        onDispose { viewModel.stop() }
    }

    val traceColor = MaterialTheme.colorScheme.primary
    val thresholdColor = MaterialTheme.colorScheme.error
    val barTrackColor = MaterialTheme.colorScheme.surfaceVariant
    val barFillColor = MaterialTheme.colorScheme.primary

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sensor_test_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.sensor_test_back)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!micGranted) {
                SleepCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.sensor_test_permission_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.sensor_test_permission_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }) {
                            Text(stringResource(R.string.sensor_test_permission_action))
                        }
                    }
                }
            }

            SleepCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.sensor_test_accel_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(96.dp)
                    ) {
                        val trace = state.accelTrace
                        if (trace.size >= 2) {
                            val path = Path()
                            trace.forEachIndexed { index, value ->
                                val x = size.width * index / (trace.lastIndex).coerceAtLeast(1)
                                val y = size.height -
                                    (value.coerceIn(0f, 1.5f) / 1.5f) * size.height
                                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(path = path, color = traceColor, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f))
                        }
                        // Awake threshold line at 0.15 of the 1.5 display ceiling.
                        val thresholdY = size.height - (0.15f / 1.5f) * size.height
                        drawLine(
                            color = thresholdColor,
                            start = Offset(0f, thresholdY),
                            end = Offset(size.width, thresholdY),
                            strokeWidth = 1.5f
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            if (state.isMoving) R.string.sensor_test_moving
                            else R.string.sensor_test_still
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.isMoving) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = stringResource(R.string.sensor_test_accel_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            SleepCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.sensor_test_mic_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val levelDb = state.micLevelDb ?: 0f
                    val fraction = (levelDb / 90f).coerceIn(0f, 1f)
                    androidx.compose.foundation.layout.BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .background(barTrackColor)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(24.dp)
                                .background(barFillColor)
                        )
                        // Tracking threshold marker (45 dB on the 0..90 scale).
                        Box(
                            modifier = Modifier
                                .offset(x = maxWidth * (45f / 90f))
                                .width(2.dp)
                                .height(24.dp)
                                .background(thresholdColor)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (!micGranted) {
                        // Denied permission must not read as a silent room: the level
                        // defaults to 0 dB, identical to the below-threshold state.
                        Text(
                            text = stringResource(R.string.sensor_test_mic_permission_required),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.sensor_test_mic_level, levelDb),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(
                                    if (levelDb > 45f) R.string.sensor_test_mic_above
                                    else R.string.sensor_test_mic_below
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Same kill-switch as tracking: while Sonar is disabled the probe card
            // is hidden entirely, so it can never verdict "viable" for a mode the
            // tracker will refuse to start.
            if (SONAR_FEATURE_ENABLED) {
            SleepCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.sensor_test_sonar_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.sensor_test_sonar_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    when (state.sonarVerdict) {
                        SensorTestViewModel.SonarVerdict.PROBING -> {
                            val left = state.sonarProbeSecondsLeft
                            Text(
                                text = if (left != null) {
                                    stringResource(R.string.sensor_test_sonar_calibrating, left)
                                } else {
                                    stringResource(R.string.sensor_test_sonar_state_calibrating)
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        SensorTestViewModel.SonarVerdict.VIABLE -> Text(
                            text = stringResource(R.string.sensor_test_sonar_verdict_viable),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        SensorTestViewModel.SonarVerdict.USE_ACCELEROMETER -> Text(
                            text = stringResource(R.string.sensor_test_sonar_verdict_accel),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        null -> Text(
                            text = stringResource(R.string.sensor_test_sonar_idle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (state.sonarState != SonarCollector.SonarCalibrationState.IDLE ||
                        state.sonarBaseline > 0f
                    ) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(
                                R.string.sensor_test_sonar_baseline,
                                String.format(Locale.US, "%.3f", state.sonarBaseline)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        state.sonarSnr?.let { snr ->
                            Text(
                                text = stringResource(
                                    R.string.sensor_test_sonar_snr,
                                    String.format(Locale.US, "%.2f", snr)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { viewModel.startSonarProbe() },
                        enabled = micGranted && state.sonarVerdict != SensorTestViewModel.SonarVerdict.PROBING,
                        modifier = Modifier.align(Alignment.Start)
                    ) {
                        Text(stringResource(R.string.sensor_test_sonar_start))
                    }
                }
            }
            }

            Text(
                text = stringResource(R.string.sensor_test_advisory),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
