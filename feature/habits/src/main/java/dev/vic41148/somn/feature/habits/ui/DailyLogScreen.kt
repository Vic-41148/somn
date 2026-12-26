package dev.vic41148.somn.feature.habits.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.LocalBar
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.SentimentVeryDissatisfied
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.CaffeineSource
import dev.vic41148.somn.core.domain.model.ExerciseIntensity
import dev.vic41148.somn.core.domain.model.ExerciseType
import dev.vic41148.somn.core.domain.model.HabitEntry
import dev.vic41148.somn.core.domain.model.HabitLog
import dev.vic41148.somn.feature.habits.HabitViewModel
import dev.vic41148.somn.feature.habits.R
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import android.text.format.DateFormat
import dev.vic41148.somn.core.ui.localization.resolve24h
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
fun DailyLogScreen(
    onNavigateToMedication: () -> Unit = {},
    onNavigateToCorrelations: () -> Unit = {},
    viewModel: HabitViewModel = hiltViewModel()
) {
    val todayLogs by viewModel.todayLogs.collectAsState()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val profile by viewModel.userProfile.collectAsState()
    val showMedication = profile?.neurodivergentProfile?.adhdMode == true ||
        profile?.neurodivergentProfile?.medicationTracking == true
    val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
    val toastFeedback by viewModel.toastFeedback.collectAsState()
    val toastText = toastFeedback?.let { stringResource(it.messageRes) }
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(toastFeedback, toastText) {
        val message = toastText ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short
            )
        } finally {
            viewModel.clearToast()
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val use24h = resolve24h(timeFormatPref, locale, DateFormat.is24HourFormat(LocalContext.current))
    val timeFormatter = remember(locale, use24h) {
        DateTimeFormatter.ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            // Lifted clear of the floating dock overlay.
            SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = 96.dp))
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp)
        ) {
        Text(
            text = stringResource(R.string.todays_log),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = stringResource(R.string.track_sleep_factors),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(20.dp))

        // ---- Caffeine ----
        HabitSection(
            title = stringResource(R.string.caffeine),
            icon = Icons.Default.Coffee,
            iconColor = MaterialTheme.colorScheme.tertiary
        ) {
            CaffeineLogForm(timeFormatter = timeFormatter) { entry -> viewModel.logEntry(entry) }
            // 4.12 F15: tonight's caffeine curve at the typical bedtime.
            val caffeineOutlook by viewModel.caffeineOutlook.collectAsState()
            caffeineOutlook?.let { outlook ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        R.string.caffeine_pk_summary,
                        kotlin.math.round(outlook.percentOfPeakAtBedtime).toInt()
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                outlook.belowQuarterAtMillis?.let { belowMillis ->
                    val belowTime = remember(belowMillis, timeFormatter) {
                        java.time.Instant.ofEpochMilli(belowMillis)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toLocalTime().format(timeFormatter)
                    }
                    Text(
                        text = stringResource(R.string.caffeine_pk_below_quarter, belowTime),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ---- Alcohol ----
        HabitSection(
            title = stringResource(R.string.alcohol),
            icon = Icons.Default.LocalBar,
            iconColor = MaterialTheme.colorScheme.secondary
        ) {
            AlcoholLogForm(timeFormatter = timeFormatter) { entry -> viewModel.logEntry(entry) }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ---- Exercise ----
        HabitSection(
            title = stringResource(R.string.exercise),
            icon = Icons.Default.DirectionsRun,
            iconColor = MaterialTheme.colorScheme.primary
        ) {
            ExerciseLogForm(timeFormatter = timeFormatter) { entry -> viewModel.logEntry(entry) }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ---- Stress ----
        HabitSection(
            title = stringResource(R.string.stress),
            icon = Icons.Default.SentimentVeryDissatisfied,
            iconColor = MaterialTheme.colorScheme.error
        ) {
            StressLogForm { entry -> viewModel.logEntry(entry) }
        }

        // ---- Medication (ADHD-gated) ----
        if (showMedication) {
            Spacer(modifier = Modifier.height(12.dp))
            HabitSection(
                title = stringResource(R.string.medication),
                icon = Icons.Default.Medication,
                iconColor = MaterialTheme.colorScheme.primaryContainer
            ) {
                TextButton(
                    onClick = onNavigateToMedication,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.open_medication_log))
                }
            }
        }

        // ---- Correlation insights ----
        // CorrelationInsightsScreen was fully built (its own ViewModel data, UI, and nav-graph
        // route already existed) but nothing anywhere ever navigated to it. This was the only
        // missing piece keeping the whole feature unreachable.
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = onNavigateToCorrelations,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.view_habit_patterns))
        }

        // ---- Today's entries ----
        if (todayLogs.isNotEmpty()) {
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.logged_today),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(8.dp))
            todayLogs.forEach { log ->
                LoggedEntryRow(log = log, timeFormatter = timeFormatter, onDelete = { viewModel.deleteLog(log) })
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
        // The floating dock overlays content (no Scaffold slot), so the column
        // ends with clearance for it instead of running underneath the pill (#214).
        Spacer(modifier = Modifier.height(96.dp))
        }
    }
}

// ---- Section card ----

@Composable
private fun HabitSection(
    title: String,
    icon: ImageVector,
    iconColor: androidx.compose.ui.graphics.Color,
    content: @Composable () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    // One animator owns the height change. This Card used to also carry animateContentSize(),
    // which ran its own tween over the same expand/collapse that AnimatedVisibility below already
    // animated on a different spec. The two chased each other, so the card rubber-banded and
    // every section under it kept sliding long after the content had settled.
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column {
            Row(
                // Padding goes inside the click target, not around it. It used to sit on the
                // parent Column, which left a 16dp dead border. A tap on the card's own
                // edge, visually part of the header, hit nothing at all.
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        onClickLabel = stringResource(if (expanded) R.string.collapse_item else R.string.expand_item, title),
                        role = Role.Button
                    ) { expanded = !expanded }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(iconColor.copy(alpha = 0.15f))
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = iconColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.Close else Icons.Default.Add,
                    contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = expanded,
                // Material's motion split: size is spatial, so it springs. Opacity is an effect,
                // so it uses a short linear-ish fade. The spring is deliberately non-bouncy,
                // these sections are stacked, and overshoot on one shoves every section below it
                // past its resting position and back, which is what made taps land on the wrong
                // card while the list was still settling.
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeIn(animationSpec = tween(durationMillis = 150)),
                exit = shrinkVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeOut(animationSpec = tween(durationMillis = 100))
            ) {
                // Header owns its own padding now, so the body supplies the sides and bottom.
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                ) {
                    content()
                }
            }
        }
    }
}

// ---- Caffeine form ----

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CaffeineLogForm(timeFormatter: DateTimeFormatter, onLog: (HabitEntry.Caffeine) -> Unit) {
    var selectedSource by rememberSaveable { mutableStateOf(CaffeineSource.COFFEE) }
    var customMg by rememberSaveable { mutableIntStateOf(selectedSource.defaultMg) }
    var hour by rememberSaveable { mutableIntStateOf(8) }
    var minute by rememberSaveable { mutableIntStateOf(0) }

    Text(stringResource(R.string.drink), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(modifier = Modifier.height(8.dp))

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CaffeineSource.entries.forEach { source ->
            FilterChip(
                selected = selectedSource == source,
                onClick = {
                    selectedSource = source
                    customMg = source.defaultMg
                },
                label = { Text(stringResource(R.string.habit_daily_log_caffeine_source, source.localizedName(), source.defaultMg)) }
            )
        }
    }

    Spacer(modifier = Modifier.height(12.dp))
    Text(stringResource(R.string.time), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TimeSliders(hour = hour, minute = minute, onHourChange = { hour = it }, onMinuteChange = { minute = it }, timeFormatter = timeFormatter)

    Spacer(modifier = Modifier.height(16.dp))
    Button(
        onClick = {
            onLog(
                HabitEntry.Caffeine(
                    mg = customMg,
                    timeOfDay = LocalTime.of(hour, minute),
                    source = selectedSource
                )
            )
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.habit_daily_log_caffeine_add, selectedSource.localizedName(), customMg))
    }
}

// ---- Alcohol form ----

@Composable
private fun AlcoholLogForm(timeFormatter: DateTimeFormatter, onLog: (HabitEntry.Alcohol) -> Unit) {
    var units by rememberSaveable { mutableFloatStateOf(1f) }
    var hour by rememberSaveable { mutableIntStateOf(19) }
    var minute by rememberSaveable { mutableIntStateOf(0) }

    Text(stringResource(R.string.habit_daily_log_alcohol_units, "%.1f".format(units)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Text(
        text = stringResource(R.string.habit_daily_log_alcohol_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Slider(
        value = units,
        onValueChange = { units = it },
        valueRange = 0.5f..10f,
        steps = 18
    )

    Spacer(modifier = Modifier.height(8.dp))
    Text(stringResource(R.string.habit_daily_log_time), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TimeSliders(hour = hour, minute = minute, onHourChange = { hour = it }, onMinuteChange = { minute = it }, timeFormatter = timeFormatter)

    Spacer(modifier = Modifier.height(16.dp))
    Button(
        onClick = {
            onLog(HabitEntry.Alcohol(units = units, timeOfDay = LocalTime.of(hour, minute)))
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.habit_daily_log_alcohol_add, "%.1f".format(units)))
    }
}

// ---- Exercise form ----

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ExerciseLogForm(timeFormatter: DateTimeFormatter, onLog: (HabitEntry.Exercise) -> Unit) {
    var selectedType by rememberSaveable { mutableStateOf(ExerciseType.WALKING) }
    var selectedIntensity by rememberSaveable { mutableStateOf(ExerciseIntensity.MODERATE) }
    var duration by rememberSaveable { mutableFloatStateOf(30f) }
    var hour by rememberSaveable { mutableIntStateOf(7) }
    var minute by rememberSaveable { mutableIntStateOf(0) }

    Text(stringResource(R.string.activity), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(modifier = Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ExerciseType.entries.forEach { type ->
            FilterChip(selected = selectedType == type, onClick = { selectedType = type }, label = { Text(type.localizedName()) })
        }
    }

    Spacer(modifier = Modifier.height(12.dp))
    Text(stringResource(R.string.intensity), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(modifier = Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ExerciseIntensity.entries.forEach { intensity ->
            FilterChip(
                selected = selectedIntensity == intensity,
                onClick = { selectedIntensity = intensity },
                label = { Text(intensity.localizedName()) }
            )
        }
    }

    Spacer(modifier = Modifier.height(12.dp))
    Text(stringResource(R.string.duration_minutes, duration.toInt()), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Slider(value = duration, onValueChange = { duration = it }, valueRange = 5f..180f, steps = 34)

    Spacer(modifier = Modifier.height(8.dp))
    Text(stringResource(R.string.habit_daily_log_time), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TimeSliders(hour = hour, minute = minute, onHourChange = { hour = it }, onMinuteChange = { minute = it }, timeFormatter = timeFormatter)

    Spacer(modifier = Modifier.height(16.dp))
    Button(
        onClick = {
            onLog(
                HabitEntry.Exercise(
                    type = selectedType,
                    durationMinutes = duration.toInt(),
                    intensity = selectedIntensity,
                    timeOfDay = LocalTime.of(hour, minute)
                )
            )
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.habit_daily_log_exercise_add, duration.toInt(), selectedType.localizedName()))
    }
}

// ---- Stress form ----

@Composable
private fun StressLogForm(onLog: (HabitEntry.Stress) -> Unit) {
    var stressLevel by rememberSaveable { mutableIntStateOf(3) }
    val labels = listOf(stringResource(R.string.habit_daily_log_stress_very_calm), stringResource(R.string.habit_daily_log_stress_calm), stringResource(R.string.habit_daily_log_stress_neutral), stringResource(R.string.habit_daily_log_stress_stressed), stringResource(R.string.habit_daily_log_stress_very_stressed))

    Text(
        text = labels[stressLevel - 1],
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold
    )

    Spacer(modifier = Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        labels.forEachIndexed { index, _ ->
            Text(
                text = "${index + 1}",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (stressLevel == index + 1)
                            MaterialTheme.colorScheme.primaryContainer
                        else
                            androidx.compose.ui.graphics.Color.Transparent
                    )
                    .clickable { stressLevel = index + 1 }
                    .padding(horizontal = 8.dp, vertical = 12.dp)
            )
        }
    }

    Spacer(modifier = Modifier.height(16.dp))
    Button(
        onClick = { onLog(HabitEntry.Stress(level = stressLevel)) },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.log_stress_level, stressLevel))
    }
}

// ---- Shared time sliders ----

@Composable
private fun TimeSliders(
    hour: Int,
    minute: Int,
    onHourChange: (Int) -> Unit,
    onMinuteChange: (Int) -> Unit,
    timeFormatter: DateTimeFormatter
) {
    val time = LocalTime.of(hour, (minute / 15) * 15)
    Text(
        text = time.format(timeFormatter),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
    Slider(value = hour.toFloat(), onValueChange = { onHourChange(it.toInt()) }, valueRange = 0f..23f, steps = 22)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(LocalTime.of(0, 0).format(timeFormatter), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(LocalTime.of(23, 0).format(timeFormatter), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---- Logged entry row ----

@Composable
private fun LoggedEntryRow(log: HabitLog, timeFormatter: DateTimeFormatter, onDelete: () -> Unit) {
    // The Card carries the section tint and a leading type icon now. It used to be a bare
    // `surface` card with text only. On dark theme surface is near-identical to the
    // background, so entries read as loose floating text with a stray X beside them.
    val (icon, tint) = when (log.entry) {
        is HabitEntry.Caffeine -> Icons.Default.Coffee to MaterialTheme.colorScheme.tertiary
        is HabitEntry.Alcohol -> Icons.Default.LocalBar to MaterialTheme.colorScheme.secondary
        is HabitEntry.Exercise -> Icons.Default.DirectionsRun to MaterialTheme.colorScheme.primary
        is HabitEntry.Stress -> Icons.Default.SentimentVeryDissatisfied to MaterialTheme.colorScheme.error
        is HabitEntry.Medication -> Icons.Default.Medication to MaterialTheme.colorScheme.primary
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.15f))
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = log.entry.summary(timeFormatter),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun HabitEntry.summary(timeFormatter: DateTimeFormatter): String = when (this) {
    is HabitEntry.Caffeine -> stringResource(
        R.string.habit_caffeine_summary, source.localizedName(), mg, timeOfDay.format(timeFormatter)
    )
    is HabitEntry.Alcohol -> stringResource(
        R.string.habit_alcohol_summary, units, timeOfDay.format(timeFormatter)
    )
    is HabitEntry.Exercise -> stringResource(
        R.string.habit_exercise_summary, type.localizedName(), durationMinutes,
        intensity.localizedName(), timeOfDay.format(timeFormatter)
    )
    is HabitEntry.Stress -> {
        val label = when (level) {
            1 -> R.string.habit_daily_log_stress_very_calm
            2 -> R.string.habit_daily_log_stress_calm
            3 -> R.string.habit_daily_log_stress_neutral
            4 -> R.string.habit_daily_log_stress_stressed
            5 -> R.string.habit_daily_log_stress_very_stressed
            else -> null
        }
        if (label == null) stringResource(R.string.habit_stress_level, level)
        else stringResource(R.string.habit_stress_summary, stringResource(label))
    }
    is HabitEntry.Medication -> stringResource(
        R.string.habit_medication_summary, name, dose, timeOfDay.format(timeFormatter)
    )
}
