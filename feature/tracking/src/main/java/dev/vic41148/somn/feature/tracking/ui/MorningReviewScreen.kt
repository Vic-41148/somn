package dev.vic41148.somn.feature.tracking.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.ui.components.ColorLegendItem
import dev.vic41148.somn.core.ui.components.HypnogramWithTable
import dev.vic41148.somn.core.ui.components.MetricChip
import dev.vic41148.somn.core.ui.components.PillRow
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.SleepScoreRing
import dev.vic41148.somn.feature.tracking.R
import dev.vic41148.somn.core.ui.theme.StageAwake
import dev.vic41148.somn.core.ui.theme.StageDeep
import dev.vic41148.somn.core.ui.theme.StageLight
import dev.vic41148.somn.core.ui.theme.StageRem
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.cappedDurationMinutes
import dev.vic41148.somn.core.domain.usecase.sessionDisplayMetrics
import dev.vic41148.somn.core.domain.usecase.timestampDerivedSleepDurationMinutes
import dev.vic41148.somn.feature.tracking.SleepTrackingViewModel

@Composable
fun MorningReviewScreen(
    sessionId: Long,
    onDone: () -> Unit,
    viewModel: SleepTrackingViewModel = hiltViewModel()
) {
    val sessionFlow by viewModel.observeSession(sessionId).collectAsState(initial = null)
    val lastScore by viewModel.lastScore.collectAsState()
    val showScores by viewModel.showStreaksScores.collectAsState()
    val epochs by viewModel.epochs.collectAsState()
    val audioEvents by viewModel.audioEvents.collectAsState()
    val trackingMode by viewModel.trackingMode.collectAsState()
    val phonePlacement by viewModel.phonePlacement.collectAsState()
    val lowBreathRateSummary by viewModel.lowBreathRateSummary.collectAsState()
    val lowMovementSignalSessionId by viewModel.lowMovementSignalSessionId.collectAsState()

    var selectedMood by rememberSaveable { mutableIntStateOf(0) }
    var notes by rememberSaveable { mutableStateOf("") }

    // Reload detail state when the session completes and its sleepScore is written so
    // notification-stopped or alarm-ended reviews never stay stuck on a null/stale score.
    LaunchedEffect(sessionFlow?.id, sessionFlow?.isCompleted, sessionFlow?.sleepScore) {
        sessionFlow?.let { viewModel.loadSessionDetail(it.id) }
    }

    val session = sessionFlow ?: return
    val displayMinutes = remember(session, epochs) {
        if (epochs.isNotEmpty()) {
            timestampDerivedSleepDurationMinutes(epochs, session.startTimeMillis, session.endTimeMillis)
        } else {
            session.cappedDurationMinutes()
        }
    }
    val metrics = remember(session, epochs, trackingMode, phonePlacement) {
        sessionDisplayMetrics(
            session = session,
            epochs = epochs,
            mode = trackingMode,
            placement = phonePlacement
        )
    }
    val displayEpochs = remember(epochs, metrics.stagesNotEstimated) {
        if (metrics.stagesNotEstimated) AdaptiveStageClassifier.asStagesNotEstimated(epochs) else epochs
    }
    LaunchedEffect(session.id) {
        if (selectedMood == 0 && session.moodRating > 0) {
            selectedMood = session.moodRating
        }
        if (notes.isEmpty() && session.notes.isNotBlank()) {
            notes = session.notes
        }
    }
    val context = LocalContext.current
    val micGranted = remember {
        ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.good_morning),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Incomplete-night banner (REL-02): tracking stopped early, e.g. app/service was killed
        if (session.isPartial) {
            SleepCard(
                title = stringResource(R.string.incomplete_night),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Text(
                    text = stringResource(R.string.incomplete_night_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Oversleep banner (SESS-03)
        if (session.isOversleep) {
            SleepCard(
                title = stringResource(R.string.oversleep_detected),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Text(
                    text = stringResource(R.string.oversleep_detected_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // D4: slow breathing sounds from the night, reported here in the morning
        // instead of as an in-night alarm. Only for the session that just ended.
        val lowBreathSummary = lowBreathRateSummary
        if (lowBreathSummary != null && lowBreathSummary.sessionId == session.id && lowBreathSummary.minutes > 0) {
            SleepCard(title = stringResource(R.string.health_alert)) {
                Text(
                    text = stringResource(R.string.low_breath_rate_morning_review, lowBreathSummary.minutes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (lowMovementSignalSessionId == session.id) {
            SleepCard(
                title = stringResource(R.string.low_movement_signal_title),
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = stringResource(R.string.low_movement_signal_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Sleep Score (hidden when streaks/scores kill-switch is off, F-49, unscored naps/commutes, or unestimated tracked nights)
        if (showScores) {
            if (session.sessionType.isOvernightScored() && session.sleepScore > 0 && !metrics.efficiencyNotEstimated) {
                SleepScoreRing(
                    score = session.sleepScore,
                    size = 140.dp,
                    strokeWidth = 10.dp
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Score explanation
                lastScore?.let { score ->
                    Text(
                        text = score.explanationFor(LocalConfiguration.current.locales[0]),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        // Hypnogram
        if (epochs.isNotEmpty()) {
            SleepCard(title = stringResource(R.string.sleep_stages)) {
                val hypnogramStages = remember(displayEpochs) { displayEpochs.map { it.stage } }
                HypnogramWithTable(
                    stages = hypnogramStages,
                    modifier = Modifier.fillMaxWidth(),
                    height = 100.dp,
                    audioEvents = audioEvents,
                    startTimeMillis = session.startTimeMillis,
                    epochTimestampsMillis = remember(displayEpochs) { displayEpochs.map { it.timestampMillis } },
                    sessionEndMillis = session.endTimeMillis,
                    showStageLabels = !metrics.stagesNotEstimated
                )
                if (!metrics.stagesNotEstimated) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        ColorLegendItem(color = StageAwake, label = stringResource(R.string.stage_awake))
                        ColorLegendItem(color = StageRem, label = stringResource(R.string.stage_rem))
                        ColorLegendItem(color = StageLight, label = stringResource(R.string.stage_light))
                        ColorLegendItem(color = StageDeep, label = stringResource(R.string.stage_deep))
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        if (metrics.stagesNotEstimated) R.string.stages_not_estimated_note
                        else R.string.estimated_from_phone_movement
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Sickness Flag Card
        if (session.coughEventCount >= 3) {
            SleepCard(
                title = stringResource(R.string.health_alert),
                containerColor = MaterialTheme.colorScheme.errorContainer
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.unusual_breathing_detected),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = stringResource(R.string.frequent_coughing_detected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Key metrics
        SleepCard(title = stringResource(R.string.sleep_stats)) {
            PillRow {
                val hours = displayMinutes / 60
                val mins = displayMinutes % 60
                MetricChip(label = stringResource(R.string.duration), value = stringResource(R.string.tracking_home_duration_hr, hours, mins), modifier = Modifier.weight(1f).fillMaxHeight())
                MetricChip(label = stringResource(R.string.efficiency), value = metrics.efficiencyText, modifier = Modifier.weight(1f).fillMaxHeight())
            }
            Spacer(modifier = Modifier.height(8.dp))
            PillRow {
                MetricChip(label = stringResource(R.string.deep_sleep), value = metrics.deepText, modifier = Modifier.weight(1f).fillMaxHeight())
                MetricChip(label = stringResource(R.string.wake_events), value = "${session.wakeEvents}", modifier = Modifier.weight(1f).fillMaxHeight())
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Audio Events (hidden when only ambient/excluded events exist so it never displays 0 / 0 / 0).
        val snoreCount = audioEvents.count { it.type == AudioEventType.SNORE && !it.excludedFromStats }
        val coughCount = audioEvents.count { it.type == AudioEventType.COUGH && !it.excludedFromStats }
        val talkCount = audioEvents.count { it.type == AudioEventType.TALK && !it.excludedFromStats }
        if (snoreCount + coughCount + talkCount > 0) {
            SleepCard(title = stringResource(R.string.audio_events)) {
                PillRow {
                    MetricChip(label = stringResource(R.string.snoring), value = "$snoreCount", modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.coughs), value = "$coughCount", modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.talking), value = "$talkCount", modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Mic off means the night was silent in the data by definition, not by reality (F9).
        // Gated on no audio events so we don't mislabel an older session that did record audio,
        // and never shown for diary nights, which by design have no microphone at all.
        if (!micGranted && audioEvents.isEmpty() &&
            session.sessionType != dev.vic41148.somn.core.domain.model.SessionType.DIARY
        ) {
            SleepCard(title = stringResource(R.string.microphone_off)) {
                Text(
                    text = stringResource(R.string.microphone_off_review_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Mood rating, one full-width radio row per mood so labels never wrap.
        SleepCard(title = stringResource(R.string.how_do_you_feel)) {
            Column(modifier = Modifier.fillMaxWidth()) {
                val moods = listOf(
                    stringResource(R.string.mood_exhausted) to 1,
                    stringResource(R.string.mood_tired) to 2,
                    stringResource(R.string.mood_okay) to 3,
                    stringResource(R.string.mood_good) to 4,
                    stringResource(R.string.mood_great) to 5
                )
                moods.forEach { (label, value) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                selectedMood = value
                                viewModel.updateMood(session.id, value)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedMood == value,
                            onClick = {
                                selectedMood = value
                                viewModel.updateMood(session.id, value)
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Notes
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.notes_optional)) },
            placeholder = { Text(stringResource(R.string.how_was_your_night)) },
            minLines = 2,
            maxLines = 4
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Done button
        Button(
            onClick = {
                if (notes.isNotBlank() || session.notes.isNotBlank()) {
                    viewModel.updateNotes(session.id, notes) { onDone() }
                } else {
                    onDone()
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.done), style = MaterialTheme.typography.titleMedium)
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
