package dev.vic41148.somn.feature.tracking.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.audio.SonarCollector
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.ui.components.HypnogramWithTable
import dev.vic41148.somn.feature.tracking.R
import dev.vic41148.somn.feature.tracking.SleepTrackingViewModel
import dev.vic41148.somn.feature.tracking.service.TrackingState
import kotlinx.coroutines.delay

@Composable
fun TrackingScreen(
    onTrackingStopped: (sessionId: Long) -> Unit,
    onTrackingDiscarded: () -> Unit = {},
    viewModel: SleepTrackingViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val activeSession       by viewModel.activeSession.collectAsState()
    val epochs              by viewModel.epochs.collectAsState()
    val activeMode          by viewModel.activeTrackingMode.collectAsState()
    val calibrationState    by viewModel.sonarCalibrationState.collectAsState()
    val trackingState       by viewModel.trackingState.collectAsState()
    val audioRecordingFailed by viewModel.audioRecordingFailed.collectAsState()
    // This screen owns its own ViewModel instance (hiltViewModel() is scoped to the tracking
    // destination), so the Home instance's collection started by startTracking() never feeds
    // this screen. Start observing the active session's epochs here; the full list is emitted
    // on subscribe, so epochs written before this point still appear.
    LaunchedEffect(activeSession?.id) {
        activeSession?.id?.let { viewModel.observeEpochs(it) }
    }
    val isSonar             = activeMode == TrackingMode.SONAR
    val isCalibrating       = isSonar && calibrationState == SonarCollector.SonarCalibrationState.CALIBRATING
    // Audio features are silently absent when RECORD_AUDIO is denied; say it on the live
    // screen instead of letting the morning report look like a quiet night (K6/F9).
    val micGranted = remember {
        androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    var isUserStopping by rememberSaveable { mutableStateOf(false) }

    // Back must never strand a live session. Popping this screen mid-tracking dumps the user
    // back on Home with a running foreground service and no in-app way to stop it (the Home
    // moon button only starts sessions). Block system back for as long as the service is
    // actually tracking, the stop has to go through the explicit Wake Up button, same as the
    // alarm firing screen's BackHandler {}. Once tracking ends (Wake Up, or the service stops
    // via smart-alarm wake) the back stack unlocks again.
    BackHandler(enabled = trackingState == TrackingState.TRACKING || isUserStopping) { }

    // The notification Stop action finalizes the session in the service (F15) but does not
    // navigate this screen. When tracking drops to IDLE after we have observed it running,
    // leave the screen the same way the Wake Up button does. rememberSaveable on all three:
    // this screen is disposed while the alarm_firing route covers it during a smart wake,
    // and plain remember would lose hasSeenTracking/lastActiveSessionId, so on return the
    // already-IDLE state could never trigger the Morning Review navigation.
    var lastActiveSessionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var hasSeenTracking by rememberSaveable { mutableStateOf(false) }
    var handledStop by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(activeSession?.id) {
        activeSession?.id?.let { lastActiveSessionId = it }
    }
    LaunchedEffect(trackingState, lastActiveSessionId, hasSeenTracking, handledStop, isUserStopping) {
        if (trackingState == TrackingState.TRACKING) hasSeenTracking = true
        if (hasSeenTracking && !handledStop && !isUserStopping && trackingState == TrackingState.IDLE) {
            val id = lastActiveSessionId ?: return@LaunchedEffect
            handledStop = true
            // A discarded accidental-tap session was deleted at stop: there is
            // no Morning Review to show, leave back to Home instead.
            if (viewModel.hasSession(id)) onTrackingStopped(id) else onTrackingDiscarded()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Scrollable upper area keeps timer, hypnogram, and epoch table accessible at
        // font scale 2.0 or landscape without pushing the Wake Up control off-screen (F-14).
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Tracking indicator
            Text(
                text = stringResource(
                    if (isCalibrating) R.string.tracking_calibrating_sonar
                    else R.string.tracking_your_sleep
                ),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isCalibrating) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            if (isCalibrating) {
                Text(
                    text = stringResource(R.string.tracking_sonar_baseline_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tracking_sonar_battery_warning),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (isSonar) {
                Text(
                    text = stringResource(R.string.tracking_sonar_active),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = stringResource(R.string.tracking_sonar_battery_warning),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    text = stringResource(R.string.tracking_place_phone_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            if (!micGranted) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.tracking_mic_off_session_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            } else if (audioRecordingFailed) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        dev.vic41148.somn.feature.tracking.R.string.mic_capture_interrupted_warning
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(32.dp))

            // It is isolated in its own composable with its own 1Hz-ticking state. The per-second
            // recomposition this timer requires does not cascade into the rest of the screen
            // (hypnogram, epoch count) below it.
            ElapsedTimeText(startTimeMillis = activeSession?.startTimeMillis)

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.tracking_epochs_recorded, epochs.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Live hypnogram (last 60 epochs = ~30 min)
            if (epochs.isNotEmpty() && !isCalibrating) {
                Text(
                    text = stringResource(R.string.tracking_live_movement),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                val liveStages = remember(epochs) { epochs.takeLast(60).map { it.stage } }
                HypnogramWithTable(
                    stages = liveStages,
                    modifier = Modifier.fillMaxWidth(),
                    height = 80.dp,
                    startTimeMillis = epochs.takeLast(60).firstOrNull()?.timestampMillis,
                    epochTimestampsMillis = remember(epochs) { epochs.takeLast(60).map { it.timestampMillis } }
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Stop button stays pinned at the bottom so Wake Up is always reachable.
        FilledTonalButton(
            onClick = {
                if (handledStop || isUserStopping) return@FilledTonalButton
                val fallbackId = activeSession?.id ?: lastActiveSessionId
                isUserStopping = true
                viewModel.stopTracking(
                    context = context,
                    onStopped = { completedId ->
                        val targetId = completedId ?: fallbackId
                        if (!handledStop && targetId != null) {
                            handledStop = true
                            onTrackingStopped(targetId)
                        }
                    },
                    onDiscarded = {
                        if (!handledStop) {
                            handledStop = true
                            onTrackingDiscarded()
                        }
                    }
                )
            },
            enabled = !isUserStopping,
            modifier = Modifier
                .navigationBarsPadding()
                .size(width = 200.dp, height = 56.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Stop,
                contentDescription = stringResource(R.string.tracking_stop_cd),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.tracking_wake_up),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun ElapsedTimeText(startTimeMillis: Long?) {
    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(startTimeMillis) {
        if (startTimeMillis == null) return@LaunchedEffect
        while (true) {
            elapsedSeconds = (System.currentTimeMillis() - startTimeMillis) / 1000
            delay(1000L)
        }
    }

    val hours   = elapsedSeconds / 3600
    val minutes = (elapsedSeconds % 3600) / 60
    val seconds = elapsedSeconds % 60
    Text(
        text = String.format("%02d:%02d:%02d", hours, minutes, seconds),
        style = MaterialTheme.typography.displayLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground
    )
}
