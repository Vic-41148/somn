package dev.vic41148.somn.feature.alarm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.feature.alarm.AlarmViewModel
import dev.vic41148.somn.feature.alarm.R
import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import dev.vic41148.somn.core.domain.model.CaptchaType
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AlarmEditScreen(
    alarmId: Long = 0L,
    onSaved: () -> Unit,
    viewModel: AlarmViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val editingAlarm by viewModel.editingAlarm.collectAsState()
    
    // UI state
    var label by rememberSaveable { mutableStateOf("") }
    var wakeWindow by rememberSaveable { mutableStateOf(30f) }
    var vibrationEnabled by rememberSaveable { mutableStateOf(true) }
    var gradualVolumeSeconds by rememberSaveable { mutableIntStateOf(60) }
    var snoozeDurationMinutes by rememberSaveable { mutableIntStateOf(9) }
    var captchaTypeName by rememberSaveable { mutableStateOf(CaptchaType.NONE.name) }
    var soundUri by rememberSaveable { mutableStateOf("") }
    var showFullScreenPrompt by remember { mutableStateOf(false) }
    var isInitialized by rememberSaveable { mutableStateOf(false) }
    // Single source of truth for the edited time, seeded once per alarm (below) and
    // kept in sync from the picker. Seeding is keyed by alarm id, not by the spinner
    // flag, so a configuration-change recreation can never replay the stored alarm
    // over unsaved edits: after rotation the restored hour/minute (the user's edits)
    // win because seededAlarmId is restored with the same value.
    var hour by rememberSaveable(alarmId) { mutableIntStateOf(7) }
    var minute by rememberSaveable(alarmId) { mutableIntStateOf(0) }
    var seededAlarmId by rememberSaveable { mutableStateOf(-1L) }

    LaunchedEffect(alarmId) {
        if (alarmId > 0) {
            if (!isInitialized) viewModel.loadAlarmForEditing(alarmId)
        } else {
            viewModel.setEditingAlarm(null)
            seededAlarmId = 0L
            isInitialized = true
        }
    }

        var repeatDays by rememberSaveable(
            stateSaver = listSaver(
                save = { it.toList() },
                restore = { it.toSet() }
            )
        ) { mutableStateOf(emptySet<Int>()) }

        // Hoisted to screen level, outside AnimatedVisibility. rememberTimePickerState used
        // to live inside the AnimatedVisibility content, so the dial's state (including its
        // needle-animation clock) was tied to the enter/exit subcomposition, after tapping
        // AM/PM and dragging, the needle froze while the time still moved. It survives now.
        //
        // The AM/PM toggle inside the Material3 picker mutates `isAfternoon` on the *same*
        // state object, whose internal needle Animatable is then left pointing at a stale
        // angle, the first drag after the flip can orphan the draw layer so the hand stops
        // drawing until the screen reopens. Rebuild the picker with a fresh state (and a
        // fresh needle animation) whenever AM/PM flips and no finger is down, the policy
        // lives in AlarmTimePickerState.kt and is unit-tested.
        val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
        val resolvedIs24Hour = dev.vic41148.somn.core.ui.localization.resolve24h(
            timeFormatPref,
            LocalConfiguration.current.locales[0],
            DateFormat.is24HourFormat(LocalContext.current)
        )
        val initialPickerState = rememberTimePickerState(
            initialHour = hour,
            initialMinute = minute,
            is24Hour = resolvedIs24Hour
        )
        var timePickerState by remember(resolvedIs24Hour) { mutableStateOf<TimePickerState>(initialPickerState) }
        LaunchedEffect(timePickerState.hour, timePickerState.minute) {
            hour = timePickerState.hour
            minute = timePickerState.minute
        }
        var activePointers by remember { mutableIntStateOf(0) }
        var lastNoon by remember { mutableStateOf(if (timePickerState.hour >= 12) 1 else 0) }

        val pickerSelection = timePickerState.selection
        LaunchedEffect(timePickerState.hour >= 12, activePointers, pickerSelection) {
            val nowPm = timePickerState.hour >= 12
            val selectionIsHour = pickerSelection == TimePickerSelectionMode.Hour
            when {
                alarmPickerShouldRebuild(
                    pointerDown = activePointers > 0,
                    nowPm = nowPm,
                    lastPm = lastNoon == 1,
                    selectionIsHour = selectionIsHour
                ) -> {
                    lastNoon = if (nowPm) 1 else 0
                    timePickerState = rebuiltAlarmPickerState(timePickerState)
                }
                // Only sync lastNoon when no rebuild is pending: in Minute mode (or while
                // dragging) a noon flip stays deferred in lastNoon until Hour selection
                // returns and the finger is up, then the rebuild above fires.
                else -> if (selectionIsHour && activePointers == 0) {
                    lastNoon = if (nowPm) 1 else 0
                }
            }
        }

        LaunchedEffect(editingAlarm) {
            val alarm = editingAlarm ?: return@LaunchedEffect
            // Seed exactly once per alarm id. The old isInitialized guard raced with
            // saveable restoration after rotation, replaying the stored time over
            // unsaved edits; seededAlarmId is itself saveable, so after recreation
            // it already equals this alarm's id and the block is skipped.
            if (seededAlarmId != alarm.id) {
                seededAlarmId = alarm.id
                label = alarm.label
                wakeWindow = alarm.wakeWindowMinutes.toFloat()
                repeatDays = alarm.repeatDays
                vibrationEnabled = alarm.vibrationEnabled
                gradualVolumeSeconds = alarm.gradualVolumeSeconds
                snoozeDurationMinutes = alarm.snoozeDurationMinutes
                captchaTypeName = alarm.captchaType.name
                soundUri = alarm.soundUri
                // The picker used to snapshot editingAlarm?.hour at first composition (null ->
                // 7:00) and never sync, so editing an alarm always opened showing 7:00 AM.
                hour = alarm.hour
                minute = alarm.minute
                timePickerState.hour = alarm.hour
                timePickerState.minute = alarm.minute
                isInitialized = true
            }
        }

        // The spinner fades out as the form fades in, so an edit screen opening from the
        // alarm list does not hard-cut between two surfaces (MOTION-04 entrance).
        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = !isInitialized,
                modifier = Modifier.fillMaxSize(),
                exit = fadeOut(tween(200))
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            AnimatedVisibility(
                visible = isInitialized,
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(tween(300)) +
                    scaleIn(initialScale = 0.98f, animationSpec = tween(300))
            ) {
        // The save button used to be the last child of an unscrollable Column. A Material3
        // TimePicker dial alone is ~300dp, and with the day chips, label field and wake-window
        // slider above it the button sat past the bottom of the screen on a normal phone, laid
        // out, clipped, and completely unreachable, so an alarm could never actually be saved.
        // The dial now sits FIXED above the scroll region with the button pinned below it: a
        // verticalScroll parent used to steal the dial's circular drags (vertical components
        // scroll the form instead of moving the needle), which froze the needle animation.
        val pickerContent: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .then(
                        if (LocalConfiguration.current.orientation ==
                            android.content.res.Configuration.ORIENTATION_LANDSCAPE
                        ) {
                            Modifier.heightIn(max = 230.dp)
                        } else {
                            Modifier
                        }
                    )
                    .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            when (event.type) {
                                PointerEventType.Press -> activePointers += 1
                                PointerEventType.Release ->
                                    activePointers = (activePointers - 1).coerceAtLeast(0)
                                PointerEventType.Move ->
                                    if (activePointers > 0 && event.changes.none { it.pressed }) {
                                        activePointers = 0
                                    }
                                else -> {}
                            }
                        }
                    }
                }
            ) {
                TimePicker(state = timePickerState)
            }
        }
        val fieldsContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
            // Repeat Days
            Text(
                text = stringResource(R.string.repeat_on),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(8.dp))
            // Single-row round day toggles in the pill language: selected days ride
            // primary/onPrimary, the rest sit on surfaceContainerHigh. One Row, equal
            // weights, so all seven always fit instead of wrapping 5+2 like the old chips.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val days = listOf(
                    java.util.Calendar.MONDAY to stringResource(R.string.day_initial_mon),
                    java.util.Calendar.TUESDAY to stringResource(R.string.day_initial_tue),
                    java.util.Calendar.WEDNESDAY to stringResource(R.string.day_initial_wed),
                    java.util.Calendar.THURSDAY to stringResource(R.string.day_initial_thu),
                    java.util.Calendar.FRIDAY to stringResource(R.string.day_initial_fri),
                    java.util.Calendar.SATURDAY to stringResource(R.string.day_initial_sat),
                    java.util.Calendar.SUNDAY to stringResource(R.string.day_initial_sun)
                )
                days.forEach { (calendarDay, initial) ->
                    val isSelected = repeatDays.contains(calendarDay)
                    val container by animateColorAsState(
                        targetValue = if (isSelected)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                        label = "dayToggle"
                    )
                    val content by animateColorAsState(
                        targetValue = if (isSelected)
                            MaterialTheme.colorScheme.onPrimary
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "dayToggleContent"
                    )
                    val toggleLabel = stringResource(
                        if (isSelected) R.string.remove_repeat_day else R.string.add_repeat_day,
                        initial
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            // 48dp minimum touch target: the visible circle stays
                            // compact so all seven fit, the tap area doesn't.
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(
                                onClickLabel = toggleLabel,
                                role = androidx.compose.ui.semantics.Role.Checkbox
                            ) {
                                repeatDays = if (isSelected) {
                                    repeatDays - calendarDay
                                } else {
                                    repeatDays + calendarDay
                                }
                            }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .aspectRatio(1f)
                                .clip(CircleShape)
                                .background(container)
                        ) {
                            Text(
                                text = initial,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = content
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.label_optional)) },
                singleLine = true
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Wake window slider. Zero is a first-class stop, not just the bottom of
            // the range: SmartAlarmUseCase treats a non-positive window as "ring only
            // at the set time" (#170), so 0 means smart wake off.
            Text(
                text = if (wakeWindow.toInt() == 0) {
                    stringResource(R.string.wake_window_off)
                } else {
                    stringResource(R.string.wake_window, wakeWindow.toInt())
                },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = wakeWindow,
                onValueChange = { wakeWindow = it },
                valueRange = 0f..45f,
                steps = 8,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = if (wakeWindow.toInt() == 0) {
                    stringResource(R.string.wake_window_off_description)
                } else {
                    stringResource(R.string.wake_window_description)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(20.dp))

            val ringtoneLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (result.resultCode == Activity.RESULT_OK) {
                    val pickedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                    }
                    soundUri = if (pickedUri == null || pickedUri == Settings.System.DEFAULT_ALARM_ALERT_URI) {
                        ""
                    } else {
                        pickedUri.toString()
                    }
                }
            }
            val defaultSoundLabel = stringResource(R.string.alarm_sound_default)
            val customSoundLabel = stringResource(R.string.alarm_sound_custom)
            val pickerTitle = stringResource(R.string.alarm_sound_picker_title)
            val soundDisplayName = remember(soundUri, defaultSoundLabel, customSoundLabel, context) {
                if (soundUri.isBlank()) {
                    defaultSoundLabel
                } else {
                    runCatching {
                        RingtoneManager.getRingtone(context, Uri.parse(soundUri))?.getTitle(context)
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: customSoundLabel
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                        val existingUri = if (soundUri.isNotBlank()) {
                            runCatching { Uri.parse(soundUri) }.getOrNull()
                        } else {
                            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        }
                        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
                        }
                        runCatching { ringtoneLauncher.launch(intent) }
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.alarm_sound),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = soundDisplayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.alarm_vibration),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = vibrationEnabled,
                    onCheckedChange = { vibrationEnabled = it }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = if (gradualVolumeSeconds <= 0) {
                    stringResource(R.string.alarm_gradual_volume_off)
                } else {
                    stringResource(R.string.alarm_gradual_volume_seconds, gradualVolumeSeconds)
                },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Start)
            )
            Slider(
                value = gradualVolumeSeconds.toFloat().coerceIn(0f, 120f),
                onValueChange = { raw ->
                    gradualVolumeSeconds = ((raw / 15f).roundToInt() * 15).coerceIn(0, 120)
                },
                valueRange = 0f..120f,
                steps = 7,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.alarm_snooze_duration),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(5, 9, 10, 15).forEach { minutes ->
                    FilterChip(
                        selected = snoozeDurationMinutes == minutes,
                        onClick = { snoozeDurationMinutes = minutes },
                        label = { Text(stringResource(R.string.alarm_snooze_minutes, minutes)) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.alarm_captcha_override),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(8.dp))
            val selectedCaptcha = runCatching { CaptchaType.valueOf(captchaTypeName) }
                .getOrDefault(CaptchaType.NONE)
            val captchaOptions = listOf(
                CaptchaType.NONE to stringResource(R.string.captcha_use_default),
                CaptchaType.MATH to stringResource(R.string.captcha_math),
                CaptchaType.SHAKE to stringResource(R.string.captcha_shake),
                CaptchaType.QR_SCAN to stringResource(R.string.captcha_qr),
                CaptchaType.NFC to stringResource(R.string.captcha_nfc)
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                captchaOptions.forEach { (type, chipLabel) ->
                    FilterChip(
                        selected = selectedCaptcha == type,
                        onClick = { captchaTypeName = type.name },
                        label = { Text(chipLabel) }
                    )
                }
            }

                Spacer(modifier = Modifier.height(24.dp))
        }
        val saveRowContent: @Composable () -> Unit = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp)
                    .navigationBarsPadding(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = {
                        val chosenCaptcha = runCatching { CaptchaType.valueOf(captchaTypeName) }
                            .getOrDefault(CaptchaType.NONE)
                        if (alarmId > 0 && editingAlarm != null) {
                            viewModel.updateAlarm(
                                editingAlarm!!.copy(
                                    hour = timePickerState.hour,
                                    minute = timePickerState.minute,
                                    label = label,
                                    repeatDays = repeatDays,
                                    wakeWindowMinutes = wakeWindow.toInt(),
                                    vibrationEnabled = vibrationEnabled,
                                    gradualVolumeSeconds = gradualVolumeSeconds,
                                    snoozeDurationMinutes = snoozeDurationMinutes,
                                    captchaType = chosenCaptcha,
                                    soundUri = soundUri
                                )
                            )
                        } else {
                            viewModel.createAlarm(
                                hour = timePickerState.hour,
                                minute = timePickerState.minute,
                                label = label,
                                captchaType = chosenCaptcha.name,
                                repeatDays = repeatDays,
                                wakeWindowMinutes = wakeWindow.toInt(),
                                vibrationEnabled = vibrationEnabled,
                                gradualVolumeSeconds = gradualVolumeSeconds,
                                snoozeDurationMinutes = snoozeDurationMinutes,
                                soundUri = soundUri
                            )
                        }
                        if (needsFullScreenIntentPrompt(
                                Build.VERSION.SDK_INT,
                                canUseFullScreenIntentCompat(context)
                            )
                        ) {
                            showFullScreenPrompt = true
                        } else {
                            onSaved()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (alarmId > 0) stringResource(R.string.update_alarm) else stringResource(R.string.save_alarm))
                }
            }
        }
        val isLandscape = LocalConfiguration.current.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp)
                .padding(top = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = if (alarmId > 0) stringResource(R.string.edit_alarm) else stringResource(R.string.new_alarm),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(16.dp))

            // In landscape the dial's intrinsic height can exceed the short screen
            // height and push the pinned save row off the bottom (clipped to a
            // sliver). Cap the dial height there so the button row always fits;
            // the Material3 dial sizes itself from the height constraint.
            if (isLandscape) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        pickerContent()
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            fieldsContent()
                        }
                        saveRowContent()
                    }
                }
            } else {
                pickerContent()
                Spacer(modifier = Modifier.height(16.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    fieldsContent()
                }
                saveRowContent()
            }
            if (showFullScreenPrompt) {
                AlertDialog(
                    onDismissRequest = {
                        showFullScreenPrompt = false
                        onSaved()
                    },
                    title = { Text(stringResource(R.string.fsi_prompt_title)) },
                    text = { Text(stringResource(R.string.fsi_prompt_body)) },
                    confirmButton = {
                        TextButton(onClick = {
                            showFullScreenPrompt = false
                            runCatching { context.startActivity(fullScreenIntentSettingsIntent(context)) }
                            onSaved()
                        }) {
                            Text(stringResource(R.string.fsi_open_settings))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            showFullScreenPrompt = false
                            onSaved()
                        }) {
                            Text(stringResource(R.string.fsi_not_now))
                        }
                    }
                )
            }
            }
        }
    }
}
