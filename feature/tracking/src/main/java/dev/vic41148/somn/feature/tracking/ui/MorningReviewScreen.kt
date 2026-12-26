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
import dev.vic41148.somn.feature.tracking.SleepTrackingViewModel

@Composable
fun MorningReviewScreen(
    sessionId: Long,
    onDone: () -> Unit,
    viewModel: SleepTrackingViewModel = hiltViewModel()
) {
    val sessionFlow by viewModel.observeSession(sessionId).collectAsState(initial = null)
    val lastScore by viewModel.lastScore.collectAsState()
    val epochs by viewModel.epochs.collectAsState()
    val audioEvents by viewModel.audioEvents.collectAsState()

    var selectedMood by rememberSaveable { mutableIntStateOf(0) }
    var notes by rememberSaveable { mutableStateOf("") }

    // Reload detail state when the session completes and its sleepScore is written so
    // notification-stopped or alarm-ended reviews never stay stuck on a null/stale score.
    LaunchedEffect(sessionFlow?.id, sessionFlow?.isCompleted, sessionFlow?.sleepScore) {
        sessionFlow?.let { viewModel.loadSessionDetail(it.id) }
    }

    val session = sessionFlow ?: return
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
            text = "Good Morning!".localized(),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Incomplete-night banner (REL-02): tracking stopped early, e.g. app/service was killed
        if (session.isPartial) {
            SleepCard(
                title = "Incomplete Night".localized(),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Text(
                    text = "Tracking stopped early. This session may be missing data from later in the night.".localized(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Oversleep banner (SESS-03)
        if (session.isOversleep) {
            SleepCard(
                title = "Oversleep Detected".localized(),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Text(
                    text = ("This session ran well beyond your target sleep duration. Oversleeping can " +
                        "leave you groggy. Consider a consistent wake time even on rest days.").localized(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Sleep Score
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

        // Hypnogram
        if (epochs.isNotEmpty()) {
            SleepCard(title = "Sleep Stages".localized()) {
                val hypnogramStages = remember(epochs) { epochs.map { it.stage } }
                HypnogramWithTable(
                    stages = hypnogramStages,
                    modifier = Modifier.fillMaxWidth(),
                    height = 100.dp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ColorLegendItem(color = StageAwake, label = "Awake".localized())
                    ColorLegendItem(color = StageRem, label = "REM".localized())
                    ColorLegendItem(color = StageLight, label = "Light".localized())
                    ColorLegendItem(color = StageDeep, label = "Deep".localized())
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Sickness Flag Card
        if (session.coughEventCount >= 3) {
            SleepCard(
                title = "Health Alert".localized(),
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
                            text = "Unusual breathing patterns detected".localized(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = "We noticed frequent coughing during the night. Monitor your symptoms.".localized(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Key metrics
        SleepCard(title = "Sleep Stats".localized()) {
            PillRow {
                val hours = session.sleepDurationMinutes / 60
                val mins = session.sleepDurationMinutes % 60
                MetricChip(label = "Duration".localized(), value = stringResource(R.string.tracking_home_duration_hr, hours, mins), modifier = Modifier.weight(1f).fillMaxHeight())
                MetricChip(label = "Efficiency".localized(), value = "${session.sleepEfficiency.toInt()}%", modifier = Modifier.weight(1f).fillMaxHeight())
            }
            Spacer(modifier = Modifier.height(8.dp))
            PillRow {
                MetricChip(label = "Deep Sleep".localized(), value = "${session.deepSleepPercent.toInt()}%", modifier = Modifier.weight(1f).fillMaxHeight())
                MetricChip(label = "Wake Events".localized(), value = "${session.wakeEvents}", modifier = Modifier.weight(1f).fillMaxHeight())
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Audio Events
        if (audioEvents.isNotEmpty()) {
            SleepCard(title = "Audio Events".localized()) {
                PillRow {
                    val snoreCount = audioEvents.count { it.type == AudioEventType.SNORE }
                    val coughCount = audioEvents.count { it.type == AudioEventType.COUGH }
                    val talkCount = audioEvents.count { it.type == AudioEventType.TALK }
                    MetricChip(label = "Snoring".localized(), value = "$snoreCount", modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = "Coughs".localized(), value = "$coughCount", modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = "Talking".localized(), value = "$talkCount", modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Mic off means the night was silent in the data by definition, not by reality (F9).
        // Gated on no audio events so we don't mislabel an older session that did record audio.
        if (!micGranted && audioEvents.isEmpty()) {
            SleepCard(title = "Microphone off".localized()) {
                Text(
                    text = ("Microphone access is off, so audio events, snoring and breathing " +
                        "analysis were not recorded. Sleep stages still come from motion.").localized(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Mood rating, one full-width radio row per mood so labels never wrap.
        SleepCard(title = "How do you feel?".localized()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                val moods = listOf("Exhausted" to 1, "Tired" to 2, "Okay" to 3, "Good" to 4, "Great" to 5)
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
            label = { Text("Notes (optional)".localized()) },
            placeholder = { Text("How was your night?".localized()) },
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
            Text("Done".localized(), style = MaterialTheme.typography.titleMedium)
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
