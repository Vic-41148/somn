package dev.vic41148.somn.feature.analytics.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.pm.PackageManager
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import dev.vic41148.somn.core.ui.theme.SomnMotion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepScore
import dev.vic41148.somn.core.domain.model.notableSoundsCount
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.EditSessionTimeError
import dev.vic41148.somn.core.domain.usecase.sessionDisplayMetrics
import dev.vic41148.somn.core.ui.components.AdaptiveSegmentedSelector
import dev.vic41148.somn.core.ui.components.AudioTimeline
import dev.vic41148.somn.core.ui.components.ExpandablePickerCard
import dev.vic41148.somn.core.ui.components.HypnogramWithTable
import dev.vic41148.somn.core.ui.components.MetricChip
import dev.vic41148.somn.core.ui.components.PillRow
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.SleepScoreRing
import dev.vic41148.somn.core.ui.components.label
import dev.vic41148.somn.core.ui.localization.resolve24h
import dev.vic41148.somn.feature.analytics.AnalyticsViewModel
import dev.vic41148.somn.feature.analytics.R
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface SessionDetailLoadState {
    data object Loading : SessionDetailLoadState
    data object Missing : SessionDetailLoadState
    data class Found(val session: dev.vic41148.somn.core.domain.model.SleepSession) : SessionDetailLoadState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionDetailScreen(
    sessionId: Long,
    onBack: () -> Unit,
    viewModel: AnalyticsViewModel = hiltViewModel()
) {
    val loadState by produceState<SessionDetailLoadState>(
        initialValue = SessionDetailLoadState.Loading,
        key1 = sessionId
    ) {
        viewModel.observeSession(sessionId).collect { loaded ->
            value = if (loaded != null) {
                SessionDetailLoadState.Found(loaded)
            } else {
                SessionDetailLoadState.Missing
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(sessionId) {
        viewModel.ensureDefaultTags()
    }
    val session = when (val state = loadState) {
        is SessionDetailLoadState.Found -> state.session
        SessionDetailLoadState.Loading, SessionDetailLoadState.Missing -> {
            val allowSleepDetailScreenshots by viewModel.allowSleepDetailScreenshots.collectAsState()
            dev.vic41148.somn.core.ui.components.SecureScreen(enabled = !allowSleepDetailScreenshots)
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("") },
                        navigationIcon = {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                            }
                        }
                    )
                }
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    if (state is SessionDetailLoadState.Loading) {
                        CircularProgressIndicator()
                    } else {
                        Text(
                            text = stringResource(R.string.session_not_found),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            return
        }
    }
    
    val audioEvents by viewModel.observeAudioEvents(sessionId).collectAsState(initial = emptyList())
    val epochs by viewModel.observeEpochs(sessionId).collectAsState(initial = emptyList())
    val externalVitals by produceState<dev.vic41148.somn.core.domain.model.ExternalVitalsSnapshot?>(
        initialValue = null,
        key1 = sessionId
    ) {
        value = viewModel.getExternalVitals(sessionId)
    }
    val fusionAssessment by produceState<dev.vic41148.somn.core.domain.usecase.WearableFusionAssessment?>(
        initialValue = null,
        key1 = sessionId,
        key2 = externalVitals,
        key3 = epochs.size
    ) {
        val vitals = externalVitals
        value = if (vitals != null && vitals.hasAnyData && epochs.isNotEmpty()) {
            viewModel.assessWearableFusion(session, epochs, vitals.restingHeartRateBpm)
        } else {
            null
        }
    }

    val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
    val trackingMode by viewModel.trackingMode.collectAsState()
    val phonePlacement by viewModel.phonePlacement.collectAsState()
    val showScores by viewModel.showStreaksScores.collectAsState()
    val allowSleepDetailScreenshots by viewModel.allowSleepDetailScreenshots.collectAsState()
    val scoreDetails by produceState<SleepScore?>(
        initialValue = null,
        key1 = session,
        key2 = epochs
    ) {
        value = viewModel.scoreDetailsForSession(session, epochs)
    }
    val locale = LocalConfiguration.current.locales[0]
    val use24h = resolve24h(timeFormatPref, locale, DateFormat.is24HourFormat(LocalContext.current))
    val sessionZone = remember(session.timezoneId) {
        runCatching { ZoneId.of(session.timezoneId) }.getOrElse { ZoneId.systemDefault() }
    }
    val dateFormat = remember(locale, sessionZone) {
        SimpleDateFormat("EEEE, MMM d, yyyy", locale).apply {
            timeZone = java.util.TimeZone.getTimeZone(sessionZone.id)
        }
    }
    val timeFormat = remember(locale, use24h, sessionZone) {
        SimpleDateFormat(if (use24h) "HH:mm" else "h:mm a", locale).apply {
            timeZone = java.util.TimeZone.getTimeZone(sessionZone.id)
        }
    }
    val context = LocalContext.current

    // Sleep-talk clips live here: no screenshots, no recordings, no switcher thumbnail,
    // unless the user turned that protection off in Settings > Privacy to share a night.
    dev.vic41148.somn.core.ui.components.SecureScreen(enabled = !allowSleepDetailScreenshots)

    var showEditTimesDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
    var selectedAudioEventId by remember { mutableStateOf<Long?>(null) }
    var eventFilter by remember { mutableStateOf<AudioEventType?>(null) }
    var timelineExpanded by remember { mutableStateOf(false) }
    var pendingClipExport by remember { mutableStateOf<AudioEvent?>(null) }
    val clipExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri ->
        val event = pendingClipExport
        pendingClipExport = null
        if (uri != null && event != null) viewModel.exportClipTo(context, event, uri)
    }
    val epochsCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        // Placement/mode are the current preference values, the same source the
        // display metrics above use; sessions do not persist their own values.
        if (uri != null) {
            viewModel.exportEpochsCsvTo(
                context, epochs, sessionZone, uri,
                placement = phonePlacement, mode = trackingMode
            )
        }
    }
    val visibleEvents = remember(audioEvents, eventFilter) {
        if (eventFilter == null) audioEvents
        else audioEvents.filter { it.type == eventFilter }
    }
    val clipEvents = remember(visibleEvents) {
        visibleEvents.filter { it.clipPath != null }
    }
    val clipsZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportAllClipsZipTo(context, clipEvents, uri)
        }
    }
    val clipPlayer = rememberAudioClipPlayer { path ->
        withContext(Dispatchers.IO) { viewModel.playableClip(path) }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, clipPlayer) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                clipPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val effectiveSelectedAudioEventId = clipPlayer.activeEventId ?: selectedAudioEventId
    // F-2 retroactive: sessions stored before the fix (restored backups) can
    // carry epoch-count durations that exceed time in bed; display the
    // timestamp-derived duration whenever epochs are available.
    val displaySleepMinutes = remember(epochs, session) {
        if (epochs.isNotEmpty()) {
            dev.vic41148.somn.core.domain.usecase.timestampDerivedSleepDurationMinutes(
                epochs, session.startTimeMillis, session.endTimeMillis
            )
        } else {
            session.sleepDurationMinutes
        }
    }
    val displayEfficiencyPercent = if (session.timeInBedMinutes > 0) {
        (displaySleepMinutes * 100 / session.timeInBedMinutes).coerceIn(0, 100)
    } else {
        session.sleepEfficiency.toInt()
    }
    // F-1/F-12/v0.2.8: flat-signal (or all-UNKNOWN) nights show stages and efficiency as not estimated,
    // retroactively for stored pre-F-1 sessions whose epochs are all one flat stage.
    val metrics = remember(session, epochs, displayEfficiencyPercent, trackingMode, phonePlacement) {
        sessionDisplayMetrics(
            session = session,
            epochs = epochs,
            efficiencyPercentOverride = displayEfficiencyPercent,
            mode = trackingMode,
            placement = phonePlacement
        )
    }
    val stagesNotEstimated = metrics.stagesNotEstimated
    val displayEpochs = remember(epochs, stagesNotEstimated) {
        if (stagesNotEstimated) AdaptiveStageClassifier.asStagesNotEstimated(epochs) else epochs
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.delete_session_title)) },
            text = { Text(stringResource(R.string.delete_session_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    viewModel.deleteSession(session)
                    onBack()
                }) {
                    Text(
                        stringResource(R.string.delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(dateFormat.format(Date(session.startTimeMillis))) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = { showDeleteConfirm = true }) {
                        Icon(Icons.Default.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.error)
                    }
                }
            )
        },
        bottomBar = {
            if (clipEvents.isNotEmpty()) {
                AudioNowPlayingDeck(
                    events = clipEvents,
                    player = clipPlayer,
                    formatTime = { millis -> timeFormat.format(Date(millis)) }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Score
            if (showScores) {
                if (session.sessionType.isOvernightScored() && session.sleepScore > 0 && !metrics.efficiencyNotEstimated) {
                    SleepScoreRing(score = session.sleepScore, size = 120.dp, strokeWidth = 10.dp)
                    scoreDetails?.let { details ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = details.explanationFor(locale),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = stringResource(sessionTypeLabelRes(session.sessionType)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))

            val timeRangeLabel = "${timeFormat.format(Date(session.startTimeMillis))} → ${timeFormat.format(Date(session.endTimeMillis))}"
            Text(
                text = if (session.editedAtMillis != null) {
                    "$timeRangeLabel · ${stringResource(R.string.session_edited)}"
                } else {
                    timeRangeLabel
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            TextButton(onClick = { showEditTimesDialog = true }) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.edit_times))
            }

            TextButton(
                onClick = { epochsCsvLauncher.launch("somn_epochs_${session.id}.csv") },
                enabled = epochs.isNotEmpty()
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.export_night_csv))
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Metrics, uniform 3-column grid so every stat reads at the same weight.
            SleepCard(title = stringResource(R.string.sleep_metrics)) {
                val hours = displaySleepMinutes / 60
                val mins = displaySleepMinutes % 60
                PillRow {
                    MetricChip(label = stringResource(R.string.duration), value = stringResource(R.string.duration_hm, hours, mins), modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.in_bed), value = stringResource(R.string.duration_hm, session.timeInBedMinutes / 60, session.timeInBedMinutes % 60), modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.efficiency), value = metrics.efficiencyText, modifier = Modifier.weight(1f).fillMaxHeight())
                }
                Spacer(modifier = Modifier.height(8.dp))
                PillRow {
                    MetricChip(
                        label = stringResource(R.string.onset),
                        value = if (metrics.onsetNotEstimated) "—" else stringResource(R.string.onset_minutes, session.sleepOnsetMinutes),
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    MetricChip(label = stringResource(R.string.deep), value = metrics.deepText, modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.rem), value = metrics.remText, modifier = Modifier.weight(1f).fillMaxHeight())
                }
                Spacer(modifier = Modifier.height(8.dp))
                PillRow {
                    MetricChip(label = stringResource(R.string.light), value = metrics.lightText, modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.wakes), value = "${session.wakeEvents}", modifier = Modifier.weight(1f).fillMaxHeight())
                    MetricChip(label = stringResource(R.string.sounds), value = "${audioEvents.notableSoundsCount()}", modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }

            if (epochs.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                SleepCard(title = stringResource(R.string.sleep_stages)) {
                    val stages = remember(displayEpochs) { displayEpochs.map { it.stage } }
                    HypnogramWithTable(
                        stages = stages,
                        modifier = Modifier.fillMaxWidth(),
                        height = 100.dp,
                        audioEvents = audioEvents,
                        startTimeMillis = session.startTimeMillis,
                        epochTimestampsMillis = remember(displayEpochs) { displayEpochs.map { it.timestampMillis } },
                        sessionEndMillis = session.endTimeMillis,
                        showStageLabels = !stagesNotEstimated
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            if (stagesNotEstimated) R.string.stages_not_estimated_note
                            else R.string.estimated_from_phone_movement
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // F-12: signal-quality state is visible instead of silently absent.
                if (stagesNotEstimated || session.avgBreathingRateBrpm == null) {
                    Spacer(modifier = Modifier.height(16.dp))
                    SleepCard(title = stringResource(R.string.signal_quality_title)) {
                        Column {
                            if (stagesNotEstimated) {
                                Text(
                                    text = stringResource(R.string.stages_not_estimated_note),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (session.avgBreathingRateBrpm == null) {
                                if (stagesNotEstimated) Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.signal_quality_breathing_not_measured),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Notes
            if (session.notes.isNotBlank()) {
                SleepCard(title = stringResource(R.string.notes)) {
                    Text(
                        text = session.notes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Morning Mood sits with the night's headline facts, not buried
            // below the fold past the audio sections.
            if (session.moodRating > 0) {
                val moodText = when (session.moodRating) {
                    1 -> stringResource(R.string.mood_exhausted)
                    2 -> stringResource(R.string.mood_tired)
                    3 -> stringResource(R.string.mood_okay)
                    4 -> stringResource(R.string.mood_good)
                    5 -> stringResource(R.string.mood_great)
                    else -> ""
                }
                SleepCard(title = stringResource(R.string.morning_mood)) {
                    Text(
                        text = moodText,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // R4: tag this night, tag presence feeds the Patterns binary predictors.
            SessionTagsCard(sessionId = sessionId, viewModel = viewModel)

            Spacer(modifier = Modifier.height(16.dp))

            // Event type filter for the timeline and recordings below. Totals
            // in Audio Events stay global.
            if (audioEvents.isNotEmpty()) {
                ExpandablePickerCard(
                    title = stringResource(R.string.filter_event_type),
                    icon = Icons.Default.FilterList,
                    iconColor = MaterialTheme.colorScheme.primary,
                    options = listOf(stringResource(R.string.all)) + AudioEventType.entries.map { it.label() },
                    selectedIndex = if (eventFilter == null) 0
                    else AudioEventType.entries.indexOf(eventFilter) + 1,
                    onSelect = {
                        eventFilter = if (it == 0) null else AudioEventType.entries[it - 1]
                        selectedAudioEventId = null
                        clipPlayer.stop()
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))
            }

            // Audio timeline: tapping a marker selects it and plays its clip, if kept.
            if (visibleEvents.isNotEmpty()) {
                SleepCard(
                    title = stringResource(R.string.audio_timeline),
                    modifier = if (!timelineExpanded) {
                        Modifier.clickable { timelineExpanded = true }
                    } else {
                        Modifier
                    },
                    onHeaderClick = { timelineExpanded = !timelineExpanded },
                    action = {
                        IconButton(onClick = { timelineExpanded = !timelineExpanded }) {
                            Icon(
                                if (timelineExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = stringResource(
                                    if (timelineExpanded) R.string.collapse_timeline
                                    else R.string.expand_timeline
                                )
                            )
                        }
                    }
                ) {
                    AnimatedVisibility(
                        visible = timelineExpanded,
                        enter = SomnMotion.expandTop(),
                        exit = SomnMotion.collapseTop()
                    ) {
                        Column {
                            val playbackState = clipPlayer.state
                            AudioTimeline(
                                events = visibleEvents,
                                sessionStartTime = session.startTimeMillis,
                                sessionDurationMillis = (session.endTimeMillis - session.startTimeMillis).coerceAtLeast(1000),
                                startLabel = timeFormat.format(Date(session.startTimeMillis)),
                                endLabel = timeFormat.format(Date(session.endTimeMillis)),
                                selectedEventId = effectiveSelectedAudioEventId,
                                onEventSelected = { event ->
                                    // Inspect without interrupting playback or popping the deck unexpectedly.
                                    selectedAudioEventId = event.id
                                },
                                formatTime = { millis -> timeFormat.format(Date(millis)) },
                                zone = sessionZone,
                                use24h = use24h,
                                playingEventId = clipPlayer.activeEventId,
                                isPlaying = playbackState is ClipPlayback.Active && !playbackState.paused,
                                onPlayClip = { event ->
                                    selectedAudioEventId = event.id
                                    clipPlayer.toggle(event)
                                }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Audio Events Summary
            if (audioEvents.isNotEmpty()) {
                SleepCard(title = stringResource(R.string.audio_events)) {
                    PillRow {
                        val snoreCount = audioEvents.count { it.type == AudioEventType.SNORE && !it.excludedFromStats }
                        val coughCount = audioEvents.count { it.type == AudioEventType.COUGH && !it.excludedFromStats }
                        val talkCount = audioEvents.count { it.type == AudioEventType.TALK && !it.excludedFromStats }
                        MetricChip(label = stringResource(R.string.snoring), value = "$snoreCount", modifier = Modifier.weight(1f).fillMaxHeight())
                        MetricChip(label = stringResource(R.string.coughs), value = "$coughCount", modifier = Modifier.weight(1f).fillMaxHeight())
                        MetricChip(label = stringResource(R.string.talking), value = "$talkCount", modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                    // F-13: Movement/Ambient/Other counted like the timeline
                    // legend (all events), so tiles and legend agree on totals.
                    Spacer(modifier = Modifier.height(8.dp))
                    PillRow {
                        val movementCount = audioEvents.count { it.type == AudioEventType.MOVEMENT }
                        val ambientCount = audioEvents.count { it.type == AudioEventType.AMBIENT }
                        val otherCount = audioEvents.count {
                            it.type == AudioEventType.SNEEZE || it.type == AudioEventType.BREATHING ||
                                it.type == AudioEventType.DEVICE_NOISE || it.type == AudioEventType.ANOMALY
                        }
                        MetricChip(label = stringResource(R.string.audio_events_movement), value = "$movementCount", modifier = Modifier.weight(1f).fillMaxHeight())
                        MetricChip(label = stringResource(R.string.audio_events_ambient), value = "$ambientCount", modifier = Modifier.weight(1f).fillMaxHeight())
                        MetricChip(label = stringResource(R.string.audio_events_other), value = "$otherCount", modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Recordings: every event that kept a clip, with one shared player.
            if (clipEvents.isNotEmpty()) {
                AudioRecordingsCard(
                    events = clipEvents,
                    player = clipPlayer,
                    formatTime = { millis -> timeFormat.format(Date(millis)) },
                    selectedEventId = effectiveSelectedAudioEventId,
                    onShareClick = { event ->
                        pendingClipExport = event
                        clipExportLauncher.launch(
                            "somn_${event.type.name.lowercase()}_${event.id}.wav"
                        )
                    },
                    onExportAllClick = {
                        clipsZipLauncher.launch("somn_clips_${session.id}.zip")
                    }
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            // External Vitals (HEALTH-01), HR/HRV/SpO2/skin temp a paired wearable wrote to Health Connect
            externalVitals?.let { vitals ->
                if (vitals.hasAnyData) {
                    // sourceApp is stored as a package name (e.g. "com.fitbit.FitbitMobile"), not
                    // a display name. Resolve it here at the UI layer rather than in the data
                    // layer, so the stable package name stays what is actually persisted.
                    val sourceLabel = remember(vitals.sourceApp) {
                        vitals.sourceApp?.let { resolveAppLabel(context, it) }
                    }
                    SleepCard(title = stringResource(R.string.vitals) + (sourceLabel?.let { " · $it" } ?: "")) {
                        PillRow {
                            vitals.avgHeartRateBpm?.let {
                                MetricChip(label = stringResource(R.string.average_hr), value = "${it.toInt()} bpm", modifier = Modifier.weight(1f).fillMaxHeight())
                            }
                            vitals.restingHeartRateBpm?.let {
                                MetricChip(label = stringResource(R.string.resting_hr), value = "${it.toInt()} bpm", modifier = Modifier.weight(1f).fillMaxHeight())
                            }
                            vitals.avgHeartRateVariabilityMs?.let {
                                MetricChip(label = stringResource(R.string.hrv), value = "${it.toInt()} ms", modifier = Modifier.weight(1f).fillMaxHeight())
                            }
                        }
                        if (vitals.avgSpo2Percent != null || vitals.avgSkinTemperatureCelsius != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            PillRow {
                                vitals.avgSpo2Percent?.let {
                                    MetricChip(label = stringResource(R.string.spo2), value = "${it.toInt()}%", modifier = Modifier.weight(1f).fillMaxHeight())
                                }
                                vitals.minSpo2Percent?.let {
                                    MetricChip(label = stringResource(R.string.min_spo2), value = "${it.toInt()}%", modifier = Modifier.weight(1f).fillMaxHeight())
                                }
                                vitals.avgSkinTemperatureCelsius?.let {
                                    MetricChip(label = stringResource(R.string.skin_temperature), value = "${"%.1f".format(it)}°C", modifier = Modifier.weight(1f).fillMaxHeight())
                                }
                            }
                        }
                        fusionAssessment?.let { fusion ->
                            when (fusion.status) {
                                dev.vic41148.somn.core.domain.usecase.WearableFusionStatus.LOW_CONFIDENCE_DISAGREEMENT -> {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = stringResource(R.string.vitals_fusion_low_confidence),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                dev.vic41148.somn.core.domain.usecase.WearableFusionStatus.INSUFFICIENT_DATA -> {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = stringResource(R.string.vitals_fusion_insufficient),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                dev.vic41148.somn.core.domain.usecase.WearableFusionStatus.AGREES -> Unit
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            // The floating dock overlays content (no Scaffold slot), trailing
            // clearance so the last card scrolls clear of the pill.
            Spacer(modifier = Modifier.height(72.dp))

        }
    }

    if (showEditTimesDialog) {
        EditSessionTimesDialog(
            initialStartMillis = session.startTimeMillis,
            initialEndMillis = session.endTimeMillis,
            initialSessionType = session.sessionType,
            timezoneId = session.timezoneId,
            use24h = use24h,
            validateWindow = viewModel::validateEditWindow,
            onDismiss = { showEditTimesDialog = false },
            onSave = { newStart, newEnd, newType ->
                viewModel.editSessionTimes(session.id, newStart, newEnd, newType)
            }
        )
    }
}

@Composable
private fun EditSessionTimesDialog(
    initialStartMillis: Long,
    initialEndMillis: Long,
    initialSessionType: SessionType,
    timezoneId: String,
    use24h: Boolean,
    validateWindow: (Long, Long) -> EditSessionTimeError?,
    onDismiss: () -> Unit,
    onSave: suspend (Long, Long, SessionType) -> EditSessionTimeError?
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val sessionZone = remember(timezoneId) {
        runCatching { ZoneId.of(timezoneId) }.getOrElse { ZoneId.systemDefault() }
    }
    val formatter = remember(locale, use24h, sessionZone) {
        val timePattern = if (use24h) "HH:mm" else "h:mm a"
        DateTimeFormatter.ofPattern(
            if (locale.language == "ru") "EEE, d MMM, $timePattern" else "EEE, MMM d, $timePattern",
            locale
        )
    }

    var startMillis by rememberSaveable { mutableLongStateOf(initialStartMillis) }
    var endMillis by rememberSaveable { mutableLongStateOf(initialEndMillis) }
    var selectedTypeName by rememberSaveable { mutableStateOf(initialSessionType.name) }
    val selectedType = SessionType.entries.firstOrNull { it.name == selectedTypeName } ?: initialSessionType
    var saveError by remember { mutableStateOf<EditSessionTimeError?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val validationError = saveError ?: validateWindow(startMillis, endMillis)
    val errorText = when (validationError) {
        EditSessionTimeError.END_NOT_AFTER_START -> stringResource(R.string.edit_times_error_order)
        EditSessionTimeError.IN_FUTURE -> stringResource(R.string.edit_times_error_future)
        EditSessionTimeError.TOO_SHORT -> stringResource(R.string.edit_times_error_short)
        EditSessionTimeError.TOO_LONG -> stringResource(R.string.edit_times_error_long)
        null -> null
    }

    fun pickDateTime(currentMillis: Long, onPicked: (Long) -> Unit) {
        val zoned = Instant.ofEpochMilli(currentMillis).atZone(sessionZone)
        DatePickerDialog(
            context,
            { _, year, month, day ->
                TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        onPicked(
                            LocalDateTime.of(year, month + 1, day, hour, minute)
                                .atZone(sessionZone)
                                .toInstant()
                                .toEpochMilli()
                        )
                    },
                    zoned.hour,
                    zoned.minute,
                    use24h
                ).show()
            },
            zoned.year,
            zoned.monthValue - 1,
            zoned.dayOfMonth
        ).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.edit_times_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.start_time),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        pickDateTime(startMillis) {
                            saveError = null
                            startMillis = it
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(Instant.ofEpochMilli(startMillis).atZone(sessionZone).format(formatter))
                }

                Text(
                    text = stringResource(R.string.end_time),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        pickDateTime(endMillis) {
                            saveError = null
                            endMillis = it
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(Instant.ofEpochMilli(endMillis).atZone(sessionZone).format(formatter))
                }

                if (initialSessionType != SessionType.DIARY) {
                    val sessionTypeLabels = SessionType.sleepKinds.associateWith {
                        stringResource(sessionTypeLabelRes(it))
                    }
                    Text(
                        text = stringResource(R.string.session_type_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AdaptiveSegmentedSelector(
                        options = SessionType.sleepKinds,
                        selectedOption = selectedType,
                        labelFor = { sessionTypeLabels.getValue(it) },
                        onSelect = { selectedTypeName = it.name },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && validationError == null,
                onClick = {
                    saving = true
                    scope.launch {
                        val effectiveType = if (initialSessionType == SessionType.DIARY) {
                            SessionType.DIARY
                        } else {
                            selectedType
                        }
                        val err = onSave(startMillis, endMillis, effectiveType)
                        saving = false
                        if (err == null) onDismiss() else saveError = err
                    }
                }
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

/**
 * R4 Tags card: chips grouped under their category headers (the MorningReview
 * moods pattern). Tagging a night feeds the Patterns screen's binary
 * predictors, five tagged nights minimum before a tag earns its own read.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionTagsCard(sessionId: Long, viewModel: AnalyticsViewModel) {
    val allTags by viewModel.allTags.collectAsState()
    val attached by viewModel.observeSessionTags(sessionId).collectAsState(initial = emptyList())
    val attachedIds = attached.map { it.id }.toSet()
    var tagsExpanded by remember { mutableStateOf(false) }
    SleepCard(
        title = stringResource(R.string.tags),
        modifier = if (!tagsExpanded) {
            Modifier.clickable { tagsExpanded = true }
        } else {
            Modifier
        },
        onHeaderClick = { tagsExpanded = !tagsExpanded },
        action = {
            IconButton(onClick = { tagsExpanded = !tagsExpanded }) {
                Icon(
                    if (tagsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(
                        if (tagsExpanded) R.string.collapse_tags else R.string.expand_tags
                    )
                )
            }
        }
    ) {
        AnimatedVisibility(
            visible = tagsExpanded,
            enter = SomnMotion.expandTop(),
            exit = SomnMotion.collapseTop()
        ) {
            Column {
                if (allTags.isEmpty()) {
                    Text(
                        stringResource(R.string.no_tags_yet),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val grouped = remember(allTags) {
                        allTags.groupBy { it.category.ifBlank { "General" } }
                    }
                    grouped.entries.forEachIndexed { groupIndex, (category, tags) ->
                        Text(
                            text = category,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            tags.forEach { tag ->
                                val isAttached = attachedIds.contains(tag.id)
                                androidx.compose.material3.FilterChip(
                                    selected = isAttached,
                                    onClick = { viewModel.toggleSessionTag(sessionId, tag.id, isAttached) },
                                    label = { Text(tag.name) },
                                    leadingIcon = if (isAttached) {
                                        { Icon(Icons.Default.Check, contentDescription = null) }
                                    } else null
                                )
                            }
                        }
                        if (groupIndex < grouped.size - 1) {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Resolves a Health Connect data-origin package name (e.g. "com.fitbit.FitbitMobile") to the
 * app's display label (e.g. "Fitbit"). It falls back to the raw package name if it is not
 * installed/resolvable, it never crashes on an unresolvable package.
 *
 * Uses the plain `getApplicationInfo(String, Int)` overload rather than the API 33+
 * `ApplicationInfoFlags` variant, this module's minSdk is 26.
 */
@Suppress("DEPRECATION")
private fun resolveAppLabel(context: Context, packageName: String): String {
    val packageManager = context.packageManager
    return try {
        val appInfo = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(appInfo).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        packageName
    }
}
