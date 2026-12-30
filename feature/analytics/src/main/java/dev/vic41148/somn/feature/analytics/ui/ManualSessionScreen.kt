package dev.vic41148.somn.feature.analytics.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import dev.vic41148.somn.core.ui.localization.resolve24h
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.ui.components.AdaptiveSegmentedSelector
import dev.vic41148.somn.feature.analytics.ManualSessionViewModel
import dev.vic41148.somn.feature.analytics.R
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualSessionScreen(
    onBack: () -> Unit,
    onSaved: () -> Unit,
    viewModel: ManualSessionViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
    val use24h = resolve24h(
        timeFormatPref,
        LocalConfiguration.current.locales[0],
        DateFormat.is24HourFormat(context)
    )

    // Default to the most common use case - adding last night's sleep the following morning:
    // woke today (or yesterday, if it is before 7am) at 07:00, went to bed the night before at
    // 23:00. Both are just starting points. The pickers adjust freely.
    val now = LocalDateTime.now()
    var defaultWake = LocalDateTime.of(now.toLocalDate(), LocalTime.of(7, 0))
    if (defaultWake.isAfter(now)) defaultWake = defaultWake.minusDays(1)
    val defaultBed = defaultWake.minusDays(1).withHour(23).withMinute(0)

    var bedMillis by rememberSaveable { mutableLongStateOf(toMillis(defaultBed)) }
    var wakeMillis by rememberSaveable { mutableLongStateOf(toMillis(defaultWake)) }
    var selectedTypeName by rememberSaveable { mutableStateOf(SessionType.MAIN_SLEEP.name) }
    val selectedSessionType = SessionType.sleepKinds.firstOrNull { it.name == selectedTypeName }
        ?: SessionType.MAIN_SLEEP

    val saved by viewModel.saved.collectAsState()

    LaunchedEffect(saved) {
        if (saved) onSaved()
    }

    val durationMinutes = ((wakeMillis - bedMillis) / 60_000).toInt()
    // A manual entry is a past night. Wake must not be in the future. A >24h span is a
    // typo (or a misunderstanding of what counts as one night), not a valid session.
    val isValid = durationMinutes >= 15 && durationMinutes <= 1440 &&
        wakeMillis <= System.currentTimeMillis()

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text(stringResource(R.string.add_manual_entry_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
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
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(R.string.manual_add_missed_night),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.manual_missed_night_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(32.dp))

            Text(
                text = stringResource(R.string.manual_bed_time),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
            DateTimeField(
                valueMillis = bedMillis,
                onPicked = { bedMillis = it },
                use24h = use24h
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = stringResource(R.string.manual_wake_time),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
            DateTimeField(
                valueMillis = wakeMillis,
                onPicked = { wakeMillis = it },
                use24h = use24h
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = stringResource(R.string.session_type_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
            val sessionTypeLabels = SessionType.sleepKinds.associateWith {
                stringResource(sessionTypeLabelRes(it))
            }
            AdaptiveSegmentedSelector(
                options = SessionType.sleepKinds,
                selectedOption = selectedSessionType,
                labelFor = { sessionTypeLabels.getValue(it) },
                onSelect = { selectedTypeName = it.name },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = when {
                    isValid -> stringResource(
                        R.string.manual_duration,
                        durationMinutes / 60,
                        durationMinutes % 60
                    )
                    wakeMillis > System.currentTimeMillis() ->
                        stringResource(R.string.manual_error_future)
                    durationMinutes < 15 ->
                        stringResource(R.string.manual_error_short)
                    else ->
                        stringResource(R.string.manual_error_long)
                },
                style = MaterialTheme.typography.titleMedium,
                color = if (isValid) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )

            Spacer(modifier = Modifier.height(32.dp))

            Button(
                onClick = { viewModel.save(bedMillis, wakeMillis, selectedSessionType) },
                enabled = isValid,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                Text(stringResource(R.string.add_session))
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.manual_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** A full-width button showing the current value. Tapping it opens the date picker then the time picker. */
@Composable
private fun DateTimeField(
    valueMillis: Long,
    onPicked: (Long) -> Unit,
    use24h: Boolean
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val dateTimeFormatter = remember(locale, use24h) {
        val timePattern = if (use24h) "HH:mm" else "h:mm a"
        DateTimeFormatter.ofPattern(
            if (locale.language == "ru") "EEE, d MMM, $timePattern" else "EEE, MMM d 'at' $timePattern",
            locale
        )
    }

    OutlinedButton(
        onClick = {
            val calendar = Calendar.getInstance().apply { timeInMillis = valueMillis }
            DatePickerDialog(
                context,
                { _, year, month, day ->
                    // After the user confirms the date, chain straight into the time picker.
                    // The user then enters the whole value in two taps instead of a picker hunt.
                    TimePickerDialog(
                        context,
                        { _, hour, minute ->
                            onPicked(
                                LocalDateTime.of(year, month + 1, day, hour, minute)
                                    .atZone(ZoneId.systemDefault())
                                    .toInstant()
                                    .toEpochMilli()
                            )
                        },
                        calendar.get(Calendar.HOUR_OF_DAY),
                        calendar.get(Calendar.MINUTE),
                        use24h
                    ).show()
                },
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH),
                calendar.get(Calendar.DAY_OF_MONTH)
            ).apply {
                // A manual entry is a past night - never let the picker land on a future date.
                datePicker.maxDate = System.currentTimeMillis()
            }.show()
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
    ) {
        Text(
            text = Instant.ofEpochMilli(valueMillis)
                .atZone(ZoneId.systemDefault())
                .format(dateTimeFormatter),
            style = MaterialTheme.typography.titleMedium
        )
    }
}

private fun toMillis(dateTime: LocalDateTime): Long =
    dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
