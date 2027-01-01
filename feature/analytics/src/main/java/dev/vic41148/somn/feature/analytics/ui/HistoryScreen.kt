package dev.vic41148.somn.feature.analytics.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import android.text.format.DateFormat
import dev.vic41148.somn.core.ui.localization.resolve24h
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.*
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.ui.components.ColorLegendItem
import dev.vic41148.somn.core.ui.components.localizedLabel
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.StatRing
import dev.vic41148.somn.core.ui.theme.ScoreTier
import dev.vic41148.somn.core.ui.theme.scoreColor
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.ReportSummary
import dev.vic41148.somn.core.domain.usecase.cappedDurationMinutes
import dev.vic41148.somn.core.domain.usecase.formatDurationShort
import dev.vic41148.somn.core.domain.usecase.hasUnestimatedEfficiency
import dev.vic41148.somn.feature.analytics.AnalyticsViewModel
import dev.vic41148.somn.feature.analytics.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// Shared across all SessionRow instances (LazyColumn runs single-threaded on the main thread).
// The previous code constructed these fresh on every row recomposition, which allocated a locale-symbol
// table lookup per row per scroll frame.
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    onSessionClick: (Long) -> Unit,
    onNavigateToCircadian: () -> Unit,
    onNavigateToTrends: () -> Unit,
    onNavigateToVitals: () -> Unit = {},
    onNavigateToReports: () -> Unit = {},
    onAddManualSession: () -> Unit,
    viewModel: AnalyticsViewModel = hiltViewModel()
) {
    val allSessions by viewModel.sessions.collectAsState()
    val sessionIdsWithEpochs by viewModel.sessionIdsWithEpochs.collectAsState()
    val rangedSessions by viewModel.rangedSessions.collectAsState()
    val summary by viewModel.summary.collectAsState()
    val rangeDays by viewModel.rangeDays.collectAsState()
    val targetSleepMinutes by viewModel.targetSleepMinutes.collectAsState()
    /** 3.7: drift-aware consistency label on the raster chart. */
    val freeRunningSchedule by viewModel.freeRunningSchedule.collectAsState()
    val alertnessCheckIns by viewModel.alertnessCheckIns.collectAsState()
    /** Spec §6.6: off hides the score ring, best and streak, raw times/stages stay. */
    val showStreaksScores by viewModel.showStreaksScores.collectAsState()
    var selectedTypeFilter by remember { mutableStateOf<SessionType?>(null) }
    var historyExpanded by remember { mutableStateOf(true) }
    val sessions = remember(rangedSessions, selectedTypeFilter) {
        if (selectedTypeFilter == null) rangedSessions
        else rangedSessions.filter { it.sessionType == selectedTypeFilter }
    }
    val selectedIds by viewModel.selectedSessionIds.collectAsState()
    val exportProgress by viewModel.exportProgress.collectAsState()
    val exportStatus by viewModel.exportStatus.collectAsState()

    val context = androidx.compose.ui.platform.LocalContext.current
    val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
    val locale = LocalConfiguration.current.locales[0]
    val use24h = resolve24h(timeFormatPref, locale, DateFormat.is24HourFormat(context))
    val historyDateFormat = remember(locale) { SimpleDateFormat("EEE, MMM d", locale) }
    val historyTimeFormat = remember(locale, use24h) {
        SimpleDateFormat(if (use24h) "HH:mm" else "h:mm a", locale)
    }

    // SAF File Picker Launcher
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            viewModel.exportSelectedSessions(context, it)
        }
    }

    // Previous code collected exportStatus here but never rendered it anywhere in this screen, export
    // success/failure messages from exportSelectedSessions() reached nobody. The fix wires it to a Snackbar
    // rather than inline Text, consistent with the same fix in SettingsScreen.
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(exportStatus) {
        exportStatus?.let { snackbarHostState.showSnackbar(it) }
    }

    androidx.compose.material3.Scaffold(
        // Same deal as SettingsScreen: this sits inside the app-level Scaffold's NavHost,
        // which already consumed the system-bar insets. Re-applying them here double-pads
        // the top and pushes the screen down next to the other tabs.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        // Lifted clear of the floating dock, which overlays content.
        snackbarHost = { androidx.compose.material3.SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = 88.dp)) },
    ) { padding ->
        // One LazyColumn for the whole screen. The header (range, summary, filter) used to
        // sit in a fixed Column above a nested list. The top half of the screen never
        // scrolled and the list fought for the remaining space. Everything scrolls as one
        // now, the way a report should read.
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header matches the other tabs (plain headline + actions, no TopAppBar
            // surface band), so this lines up exactly with Home/Habits/Settings.
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedIds.isNotEmpty()) {
                        IconButton(onClick = { viewModel.clearBulkSelection() }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.clear)
                            )
                        }
                    }
                    Text(
                        text = if (selectedIds.isNotEmpty()) stringResource(R.string.selected_sessions, selectedIds.size) else stringResource(R.string.history),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    if (selectedIds.isNotEmpty()) {
                        IconButton(onClick = { viewModel.deleteSelectedSessions() }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.delete)
                            )
                        }
                        IconButton(onClick = { launcher.launch(null) }) {
                            Icon(
                                imageVector = Icons.Default.FileDownload,
                                contentDescription = stringResource(R.string.export)
                            )
                        }
                    } else {
                        IconButton(onClick = onAddManualSession) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(R.string.add_manual_entry)
                            )
                        }
                    }
                }
            }

            // Range selector, stats header and list both follow this.
            item {
                ReportRangeRow(
                    selectedDays = rangeDays,
                    onSelect = { viewModel.selectRange(it) }
                )
            }

            // Summary header: the actual "report", averages, streak and best over the range.
            // Each ring opens Trends, where Trends breaks the same numbers down per metric.
            summary?.let { report ->
                item {
                    SummaryCard(
                        summary = report,
                        // Summary follows the range, not the type filter below:
                        // say so in the title when a type filter is active so a
                        // filtered list never reads as contradicting the header.
                        rangeLabel = rangeLabel(rangeDays, context.resources) +
                            selectedTypeFilter?.let { " · " + stringResource(sessionTypeLabelRes(it)) }.orEmpty(),
                        onRingClick = onNavigateToTrends,
                        showScores = showStreaksScores,
                        targetSleepMinutes = targetSleepMinutes
                    )
                }
            }

            // 3.7: 48h/24h double-plotted raster (SuperMemo Sleep Chart phase 1).
            // Anchored on all history, not the range filter, so drift reads whole.
            if (allSessions.isNotEmpty()) {
                item {
                    SleepRasterCard(
                        sessions = allSessions,
                        freeRunning = freeRunningSchedule,
                        latestCheckInRating = alertnessCheckIns.lastOrNull()?.rating,
                        onLogAlertnessCheckIn = { viewModel.logAlertnessCheckIn(it) }
                    )
                }
            }

            // Session type filter, same expandable-card language as the habit
            // sections, not a stock dropdown.
            if (allSessions.isNotEmpty()) {
                item {
                    dev.vic41148.somn.core.ui.components.ExpandablePickerCard(
                        title = stringResource(R.string.filter_session_type),
                        icon = Icons.Default.FilterList,
                        iconColor = MaterialTheme.colorScheme.primary,
                        options = listOf(stringResource(R.string.all_sessions)) +
                            SessionType.entries.map { stringResource(sessionTypeLabelRes(it)) },
                        selectedIndex = if (selectedTypeFilter == null) 0
                        else SessionType.entries.indexOf(selectedTypeFilter) + 1,
                        onSelect = {
                            selectedTypeFilter =
                                if (it == 0) null else SessionType.entries[it - 1]
                        }
                    )
                }
            }

            if (sessions.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = when {
                                allSessions.isEmpty() -> stringResource(R.string.no_sleep_data)
                                rangedSessions.isEmpty() -> stringResource(R.string.no_sessions_range)
                                else -> stringResource(
                                    R.string.no_type_sessions,
                                    selectedTypeFilter?.let { stringResource(sessionTypeLabelRes(it)) }.orEmpty()
                                )
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                if (exportProgress != null) {
                    item {
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { exportProgress!! },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (showStreaksScores) {
                    item {
                        // Score tier colors, the same ramp each row's score digit renders,
                        // spelled out once so the list reads as one system.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            ScoreTier.entries.forEach { tier ->
                                ColorLegendItem(color = scoreColor(tier.minScore), label = tier.localizedLabel())
                            }
                        }
                    }
                }
                item {
                    // The night list collapses like every other section, it just
                    // rests open since it is the tab's primary content.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .clickable(
                                onClickLabel = stringResource(if (historyExpanded) R.string.collapse_sessions else R.string.expand_sessions),
                                role = Role.Tab
                            ) { historyExpanded = !historyExpanded }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.sessions_count, sessions.size),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (historyExpanded) Icons.Default.ExpandLess
                            else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (historyExpanded) {
                    items(sessions, key = { it.id }) { session ->
                        val isSelected = selectedIds.contains(session.id)
                        SessionRow(
                            session = session,
                            dateFormat = historyDateFormat,
                            timeFormat = historyTimeFormat,
                            isSelected = isSelected,
                            showScores = showStreaksScores,
                            efficiencyEstimated = !session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs),
                            onLongClick = { viewModel.toggleSelection(session.id) },
                            onClick = {
                                if (selectedIds.isNotEmpty()) {
                                    viewModel.toggleSelection(session.id)
                                } else {
                                    onSessionClick(session.id)
                                }
                            }
                        )
                    }
                }
            }
            // Navigation buttons and dock clearance are unconditional: inside the
            // non-empty branch they vanished whenever a type/range filter matched
            // 0 sessions, clamping the page at the empty-state text.
            item {
                androidx.compose.material3.Button(
                    onClick = onNavigateToTrends,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
                ) {
                    Text(stringResource(R.string.view_trends))
                }
            }
            item {
                androidx.compose.material3.Button(
                    onClick = onNavigateToCircadian,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) {
                    Text(stringResource(R.string.view_circadian))
                }
            }
            item {
                androidx.compose.material3.Button(
                    onClick = onNavigateToVitals,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) {
                    Text(stringResource(R.string.view_vitals))
                }
            }
            item {
                androidx.compose.material3.Button(
                    onClick = onNavigateToReports,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp)
                ) {
                    Text(stringResource(R.string.view_reports))
                }
            }
            // The floating dock overlays content (no Scaffold slot), trailing
            // clearance so the last rows scroll clear of the pill (#214).
            item {
                Spacer(modifier = Modifier.height(96.dp))
            }
        }
    }
}

private fun rangeLabel(days: Int?, resources: android.content.res.Resources): String = when (days) {
    7 -> resources.getString(R.string.last_7_days)
    30 -> resources.getString(R.string.last_30_days)
    90 -> resources.getString(R.string.last_90_days)
    else -> resources.getString(R.string.all_time)
}

@Composable
private fun ReportRangeRow(
    selectedDays: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = listOf(7 to stringResource(R.string.week), 30 to stringResource(R.string.month), 90 to stringResource(R.string.three_months), null to stringResource(R.string.all))
    val selectedIndex = options.indexOfFirst { it.first == selectedDays }.coerceAtLeast(0)
    dev.vic41148.somn.core.ui.components.SlidingPillSelector(
        options = options.map { it.second },
        selectedIndex = selectedIndex,
        onSelect = { onSelect(options[it].first) },
        modifier = modifier
    )
}

/** Header "report": average rings plus streak/best/total so the screen answers the question. */
@Composable
private fun SummaryCard(
    summary: ReportSummary,
    rangeLabel: String,
    onRingClick: () -> Unit,
    showScores: Boolean = true,
    targetSleepMinutes: Int = 480,
    modifier: Modifier = Modifier
) {
    SleepCard(title = rangeLabel, modifier = modifier) {
        // New ring instances per range so the fill animation replays from zero on every switch.
        key(rangeLabel) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            if (showScores) {
            StatRing(
                label = stringResource(R.string.score),
                value = if (summary.hasScoredSessions) "${summary.avgScore}" else "—",
                fraction = if (summary.hasScoredSessions) summary.avgScore / 100f else 0f,
                color = if (summary.hasScoredSessions) {
                    scoreColor(summary.avgScore)
                } else {
                    MaterialTheme.colorScheme.tertiary
                },
                size = 72.dp,
                strokeWidth = 8.dp,
                onClick = onRingClick
            )
            }
            StatRing(
                label = stringResource(R.string.sleep),
                value = formatDurationShort(summary.avgDurationMinutes),
                fraction = (summary.avgDurationMinutes /
                    targetSleepMinutes.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                color = MaterialTheme.colorScheme.primary,
                size = 72.dp,
                strokeWidth = 8.dp,
                onClick = onRingClick
            )
            StatRing(
                label = stringResource(R.string.efficiency),
                value = if (summary.hasEstimatedEfficiency) "${summary.avgEfficiencyPercent}%" else "—",
                fraction = if (summary.hasEstimatedEfficiency) summary.avgEfficiencyPercent / 100f else 0f,
                color = MaterialTheme.colorScheme.tertiary,
                size = 72.dp,
                strokeWidth = 8.dp,
                onClick = onRingClick
            )
        }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            SummaryMiniStat(value = "${summary.nights}", label = nightsWordLabel(summary.nights))
            if (showScores) {
                SummaryMiniStat(value = "${summary.streakNights}", label = stringResource(R.string.night_streak))
                SummaryMiniStat(
                    value = if (summary.hasScoredSessions) "${summary.bestScore}" else "—",
                    label = stringResource(R.string.best_score)
                )
                SummaryMiniStat(
                    value = if (summary.hasScoredSessions) {
                        (if (summary.scoreDelta >= 0) "+" else "") + "${summary.scoreDelta}"
                    } else {
                        "—"
                    },
                    label = stringResource(R.string.trend)
                )
            }
        }
    }
}

@Composable
private fun SummaryMiniStat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(
    session: SleepSession,
    dateFormat: SimpleDateFormat,
    timeFormat: SimpleDateFormat,
    isSelected: Boolean,
    showScores: Boolean,
    efficiencyEstimated: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) 
                MaterialTheme.colorScheme.primaryContainer 
            else 
                MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = if (isSelected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = dateFormat.format(Date(session.startTimeMillis)),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (session.sessionType != SessionType.MAIN_SLEEP) {
                        Text(
                            text = stringResource(sessionTypeLabelRes(session.sessionType)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    text = "${timeFormat.format(Date(session.startTimeMillis))} → ${timeFormat.format(Date(session.endTimeMillis))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val cappedMinutes = session.cappedDurationMinutes()
                val hours = cappedMinutes / 60
                val mins = cappedMinutes % 60
                Text(
                    text = if (efficiencyEstimated) {
                        stringResource(R.string.session_duration_efficiency, hours, mins, session.sleepEfficiency.toInt())
                    } else {
                        "${stringResource(R.string.duration_hm, hours, mins)} • —"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                if (showScores) {
                    val hasOvernightScore = session.sessionType.isOvernightScored() && session.sleepScore > 0
                    Text(
                        text = if (hasOvernightScore) "${session.sleepScore}" else "—",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (hasOvernightScore) scoreColor(session.sleepScore)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (session.moodRating > 0) {
                    val moodText = when (session.moodRating) {
                        1 -> stringResource(R.string.mood_exhausted)
                        2 -> stringResource(R.string.mood_tired)
                        3 -> stringResource(R.string.mood_okay)
                        4 -> stringResource(R.string.mood_good)
                        5 -> stringResource(R.string.mood_great)
                        else -> ""
                    }
                    if (moodText.isNotEmpty()) {
                        Text(
                            text = moodText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
