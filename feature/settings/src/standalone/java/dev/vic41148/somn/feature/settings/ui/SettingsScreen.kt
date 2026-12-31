package dev.vic41148.somn.feature.settings.ui

import android.Manifest
import android.app.DatePickerDialog
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.flowOf
import zxingcpp.BarcodeReader
import dev.vic41148.somn.core.data.widget.WidgetRefresher
import dev.vic41148.somn.core.domain.haptic.HapticsIntensity
import dev.vic41148.somn.core.domain.model.HealthConnectStatus
import dev.vic41148.somn.core.domain.model.HemisphereOverride
import dev.vic41148.somn.core.domain.model.ThemeMode
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.ui.haptic.LocalHaptics
import dev.vic41148.somn.feature.settings.SettingsViewModel
import dev.vic41148.somn.feature.settings.updates.UpdatesSection
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    onNavigateToWindDownToolkit: () -> Unit = {},
    onNavigateToDataExport: () -> Unit = {},
    onNavigateToUpdates: () -> Unit = {},
    onNavigateToBreathing: () -> Unit = {},
    onNavigateToCognitiveWindDown: () -> Unit = {},
    onNavigateToADHDCooldown: () -> Unit = {},
    onNavigateToMenoSurvey: () -> Unit = {},
    onNavigateToLicenses: () -> Unit = {},
    onNavigateToSensorTest: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val profile by viewModel.userProfile.collectAsState()
    val menoAnswers by viewModel.menoAnswers.collectAsState()
    val exportStatus by viewModel.exportStatus.collectAsState()
    val importStatus by viewModel.importStatus.collectAsState()
    val nasSyncWorkId by viewModel.nasSyncWorkId.collectAsState()
    // The work id lives in the ViewModel, so this survives config changes instead of
    // re-guessing "the latest tagged job" among the whole WorkManager history (F4).
    val nasWorkInfoFlow = remember(nasSyncWorkId) {
        nasSyncWorkId?.let { WorkManager.getInstance(context).getWorkInfoByIdFlow(it) }
            ?: flowOf(null as WorkInfo?)
    }
    val nasWorkInfo by nasWorkInfoFlow.collectAsState(initial = null)
    val clipDeletionStatus by viewModel.clipDeletionStatus.collectAsState()
    val haptics = LocalHaptics.current

    // The raw-vibrator path bypasses the system's automatic touch-feedback gating, so when the
    // OS-level toggle is off the user should know why some effects feel muted rather than wonder.
    val systemTouchFeedbackEnabled = remember {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.HAPTIC_FEEDBACK_ENABLED,
            1
        ) != 0
    }

    // Async operation results (export/import/NAS test) used to be plain Text sitting in a long
    // scrolling layout - easy to miss, never dismissed itself, no action. Snackbars instead.
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(exportStatus) {
        exportStatus?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearExportStatus()
        }
    }
    LaunchedEffect(importStatus) {
        importStatus?.let { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(settings.nasTestResult) {
        settings.nasTestResult?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearNasTestResult()
        }
    }
    LaunchedEffect(clipDeletionStatus) {
        clipDeletionStatus?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearClipDeletionStatus()
        }
    }

    Scaffold(
        // This screen sits inside the app-level Scaffold's NavHost, which already consumed the
        // system-bar insets (innerPadding + imePadding). Re-applying them here double-pads the top
        // (~90px) and pushes the whole screen down, see Notes in SleepNavGraph.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        // Lifted clear of the floating dock, which overlays content.
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = 88.dp)) }
    ) { scaffoldPadding ->
    // Lazy so a cold entry composes only the visible rows instead of all ~20 sections:
    // opening Settings used to drop 600ms+ frames and visibly hitch the tab animation.
    // Hoisted above the LazyColumn: item-scoped remember state would reset
    // whenever its section scrolls out of view (typed NAS password included).
    var showQrSetup by remember { mutableStateOf(false) }
    var confirmingClipDeletion by remember { mutableStateOf(false) }
    var confirmingHabitPurge by remember { mutableStateOf(false) }
    var confirmingOldSessionPurge by remember { mutableStateOf(false) }
    var confirmingFullWipe by remember { mutableStateOf(false) }
        var nasHostInput by rememberSaveable { mutableStateOf(settings.nasHost) }
        var nasHostDirty by rememberSaveable { mutableStateOf(false) }
        var nasPortInput by rememberSaveable { mutableStateOf(settings.nasPort.toString()) }
        var nasPortDirty by rememberSaveable { mutableStateOf(false) }
        var nasPasswordInput by remember { mutableStateOf("") }
        // Username and Path get the same local buffer as Host/Port/Password: binding them
        // straight to the async DataStore value makes each keystroke race the encrypted
        // write, so characters are dropped and the cursor snaps to the end (K1/F1, K1/F2).
        var nasUsernameInput by rememberSaveable { mutableStateOf(settings.nasUsername) }
        var nasUsernameDirty by rememberSaveable { mutableStateOf(false) }
        var nasPathInput by rememberSaveable { mutableStateOf(settings.nasPath) }
        var nasPathDirty by rememberSaveable { mutableStateOf(false) }
    // Settings load asynchronously, so on a cold open the fields can be composed before
    // DataStore emits persisted values (even overwriting non-empty defaults like 443 / "/somn").
    // Adopt each stored value while untouched; once the user edits a field, keep their draft (F-41).
    LaunchedEffect(settings.nasHost) {
        nasHostInput = syncNasField(nasHostInput, settings.nasHost, nasHostDirty)
    }
    LaunchedEffect(settings.nasPort) {
        nasPortInput = syncNasField(nasPortInput, settings.nasPort.toString(), nasPortDirty)
    }
    LaunchedEffect(settings.nasUsername) {
        nasUsernameInput = syncNasField(nasUsernameInput, settings.nasUsername, nasUsernameDirty)
    }
    LaunchedEffect(settings.nasPath) {
        nasPathInput = syncNasField(nasPathInput, settings.nasPath, nasPathDirty)
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) showQrSetup = true
    }
    val listState = rememberLazyListState()
    // Settings search lives above the LazyColumn: item-scoped remember would reset
    // the query whenever the field scrolls out of view (same reason the other
    // form state is hoisted). Each section below declares its own match terms.
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val searchTrimmed = searchQuery.trim()
    fun settingMatches(vararg haystacks: String): Boolean = searchTrimmed.isBlank() || haystacks.any {
        settingsKeywordMatches(it, searchTrimmed) ||
            settingsKeywordMatches(russianSettingsText(it), searchTrimmed)
    }
    val showUpdates = settingMatches("Updates", "update", "upgrade", "OTA", "new version", "download", "check")
    val showProfile = settingMatches("Profile", "personal profile", "profile", "date of birth", "birth date", "age", "biological sex", "sex", "life stage", "pregnant", "pregnancy", "menopause", "cycle", "ADHD", "ASD", "autism", "neurodivergent", "профиль", "дата рождения", "пол", "возраст", "стадия жизни", "беременность", "менопауза", "цикл", "СДВГ", "аутизм")
    val showSleepTarget = settingMatches("Sleep Target", "target", "goal", "hours", "bedtime")
    val showRecovery = settingMatches("Recovery", "rest mode", "sick", "injured", "streak", "baseline")
    val showCycle = settingMatches("Cycle & hormones", "cycle", "hormone", "menopause", "period", "check-in", "symptom")
    val showHaptics = settingMatches("Haptics", "haptic", "vibration", "vibrate", "feedback", "intensity", "tap")
    val showAbout = settingMatches("About", "about", "app lock", "lock", "biometric", "PIN", "license", "open source", "version", "diagnostic", "diagnostics", "shadow", "log")
    val showAppearance = settingMatches("Appearance", "appearance", "theme", "dark", "light", "wallpaper", "dynamic color", "morning ready", "weekly rhythm", "sleep debt", "wind down", "smart alarm", "diary", "diary mode", "ритм недели", "дефицит сна", "подготовка ко сну", "умный будильник", "language", "english", "russian", "русский", "dock", "bubble", "navigation", "nav bar", "glide", "док", "пузырь", "навигация", "time format", "time", "clock", "format", "12-hour", "24-hour", "12h", "24h", "время", "формат")
    val showWakeVerify = settingMatches("Wake-Up Verification", "wake", "verification", "awake", "confirm", "alarm")
    val showSmartWake = settingMatches("Smart Wake Sensitivity", "smart wake", "sensitivity", "shake", "movement", "early wake", "gently", "умный будильник", "чувствительность")
    val showSnore = settingMatches("Anti-Snore Nudge", "snore", "snoring", "nudge", "vibrate")
    val showSleepTalk = settingMatches("Sleep-Talk Recordings", "sleep talk", "recording", "microphone", "audio", "clip", "retention", "delete")
    val showDeleteData = settingMatches("Delete Data", "delete", "erase", "wipe", "purge", "reset", "remove")
    val showSensor = settingMatches("Sensor Mode", "sensor", "accelerometer", "sonar", "tracking mode", "contactless", "pets", "nightstand")
    val showOversleep = settingMatches("Oversleep Threshold", "oversleep", "target", "late", "past")
    val showSeasonal = settingMatches("Seasonal Analysis", "seasonal", "season", "timezone", "hemisphere", "winter", "summer")
    val showCaptcha = settingMatches("Alarm CAPTCHA", "captcha", "alarm", "dismiss", "task", "QR", "math", "camera")
    val showExport = settingMatches("Data Export & Backup", "export", "backup", "restore", "import", "CSV", "JSON", "recovery key")
    val showNas = settingMatches("NAS Sync", "NAS", "sync", "WebDAV", "server", "host", "self-hosted", "upload", "HTTPS", "password")
    val showHealth = settingMatches("Health Connect", "health", "connect", "sync", "share")
    val showExperimental = settingMatches("Experimental", "experimental", "beta", "YAMNet", "ML", "model", "audio classification", "download")
    val showWindDown = settingMatches("Wind-Down Toolkit", "wind down", "wind-down", "toolkit", "breathing", "relax", "cognitive", "ADHD", "cooldown")
    val showPrivacy = settingMatches("Privacy", "privacy", "screenshot", "screenshots", "screen capture", "sleep detail", "allow screenshots", "приватность", "снимки экрана", "скриншот")
    // Search matching alone is not enough for this section: showCycle is true for everyone when
    // no search is active, which used to render an empty card for male / NOT_SPECIFIED profiles (#116).
    // The only body content today is the menopause check-in, so gate on that content: the
    // broader hasCycleProfile() gate also left an empty card for cycling/pregnant profiles (K4/F7).
    val showCycleSection = showCycle && profile?.showMenopauseFeatures == true
    val anySectionVisible = showUpdates || showProfile || showSleepTarget || showRecovery || showCycleSection ||
        showHaptics || showAbout || showAppearance || showWakeVerify || showSmartWake || showSnore ||
        showSleepTalk || showDeleteData || showSensor || showOversleep ||
        showSeasonal || showCaptcha || showExport || showNas || showHealth ||
        showExperimental || showWindDown || showPrivacy
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(scaffoldPadding),
        contentPadding = PaddingValues(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
        }

        // Search sits right under the title so it is visible on entry, sections
        // below only compose when they match.
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                placeholder = { Text("Search settings") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = settingsText("Search settings")) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = settingsText("Clear search"))
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
            )
        }
        // Profile (#115): personal details collected at onboarding, editable any time.
        if (showProfile) item {
            val profileContext = LocalContext.current
            SettingCategory(
                title = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_category),
                forceExpand = searchQuery.isNotBlank()
            ) {
            SettingSection(title = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_section)) {
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_date_of_birth),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            val initial = settings.dateOfBirth ?: LocalDate.now().minusYears(25)
                            DatePickerDialog(
                                profileContext,
                                { _, year, month, day ->
                                    viewModel.updateDateOfBirth(LocalDate.of(year, month + 1, day))
                                },
                                initial.year,
                                initial.monthValue - 1,
                                initial.dayOfMonth
                            ).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = settings.dateOfBirth?.format(
                                DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
                            ) ?: stringResource(dev.vic41148.somn.feature.settings.R.string.profile_birth_date_prompt)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_biological_sex),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    dev.vic41148.somn.core.domain.model.BiologicalSex.entries.forEach { sex ->
                        ProfileOptionCard(
                            title = stringResource(
                                when (sex) {
                                    dev.vic41148.somn.core.domain.model.BiologicalSex.MALE ->
                                        dev.vic41148.somn.feature.settings.R.string.profile_sex_male
                                    dev.vic41148.somn.core.domain.model.BiologicalSex.FEMALE ->
                                        dev.vic41148.somn.feature.settings.R.string.profile_sex_female
                                    dev.vic41148.somn.core.domain.model.BiologicalSex.NOT_SPECIFIED ->
                                        dev.vic41148.somn.feature.settings.R.string.profile_sex_not_specified
                                }
                            ),
                            selected = settings.biologicalSex == sex,
                            onClick = { viewModel.updateBiologicalSex(sex) }
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_life_stage),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val lifeStageOptions = listOf(
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.DEFAULT, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_default, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_default),
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.CYCLING, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_cycling, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_cycling),
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.PREGNANT, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_pregnant, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_pregnant),
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.POSTPARTUM, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_postpartum, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_postpartum),
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.PERIMENOPAUSE, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_perimenopause, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_perimenopause),
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.MENOPAUSE, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_menopause, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_menopause),
                        Triple(dev.vic41148.somn.core.domain.model.LifeStage.POST_MENOPAUSE, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_post_menopause, dev.vic41148.somn.feature.settings.R.string.profile_life_stage_description_post_menopause),
                    )
                    lifeStageOptions.forEach { (stage, labelRes, descriptionRes) ->
                        ProfileOptionCard(
                            title = stringResource(labelRes),
                            description = stringResource(descriptionRes),
                            selected = settings.lifeStage == stage,
                            onClick = { viewModel.updateLifeStage(stage) }
                        )
                    }
                    if (settings.lifeStage == dev.vic41148.somn.core.domain.model.LifeStage.CYCLING) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_cycle_details),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        SliderWithValueLabel(
                            value = settings.cycleLength.toFloat(),
                            onValueChange = { viewModel.updateCycleLength(it.roundToInt()) },
                            valueRange = 21f..35f,
                            steps = 13,
                            valueLabel = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_cycle_length, settings.cycleLength),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = {
                                val initial = settings.lastPeriodStartDate ?: LocalDate.now()
                                DatePickerDialog(
                                    profileContext,
                                    { _, year, month, day ->
                                        viewModel.updateLastPeriodStart(LocalDate.of(year, month + 1, day))
                                    },
                                    initial.year,
                                    initial.monthValue - 1,
                                    initial.dayOfMonth
                                ).show()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = settings.lastPeriodStartDate?.format(
                                    DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
                                ) ?: stringResource(dev.vic41148.somn.feature.settings.R.string.profile_period_date_prompt)
                            )
                        }
                    }
                    if (settings.lifeStage == dev.vic41148.somn.core.domain.model.LifeStage.PREGNANT) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_trimester_question),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            (1..3).forEach { trimester ->
                                val isActive = settings.pregnancyTrimester == trimester
                                OutlinedCard(
                                    onClick = { viewModel.updatePregnancyTrimester(trimester) },
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(
                                        width = if (isActive) 2.dp else 1.dp,
                                        color = if (isActive) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text(
                                            text = stringResource(
                                                when (trimester) {
                                                    1 -> dev.vic41148.somn.feature.settings.R.string.profile_trimester_1
                                                    2 -> dev.vic41148.somn.feature.settings.R.string.profile_trimester_2
                                                    else -> dev.vic41148.somn.feature.settings.R.string.profile_trimester_3
                                                }
                                            ),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_adhd_mode),
                        checked = settings.adhdMode,
                        onCheckedChange = { viewModel.updateAdhdMode(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_adhd_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_asd_mode),
                        checked = settings.asdMode,
                        onCheckedChange = { viewModel.updateAsdMode(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.profile_asd_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Sleep
        if (showSleepTarget || showOversleep || showSeasonal || showWindDown) item {
            SettingCategory(title = "Sleep", forceExpand = searchQuery.isNotBlank()) {

            // Sleep Target
            if (showSleepTarget) SettingSection(title = "Sleep Target") {
                    SliderWithValueLabel(
                        value = settings.targetSleepHours,
                        onValueChange = { viewModel.updateSleepTarget(it) },
                        valueRange = 5f..12f,
                        steps = 13,
                        valueLabel = String.format("%.1f hours", settings.targetSleepHours),
                        modifier = Modifier.fillMaxWidth()
                    )
                }


        

            // Oversleep Threshold (SESS-03)
            if (showOversleep) SettingSection(title = "Oversleep Threshold") {
                    val hours = settings.oversleepThresholdMinutes / 60
                    val mins = settings.oversleepThresholdMinutes % 60
                    Text(
                        text = if (hours > 0) "${hours}h ${mins}m past target" else "${mins}m past target",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Flag a session as oversleep once it runs this far beyond your target sleep hours.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    // Small slider with the same floating-value style as "Sleep Target", but snapped to
                    // 30-minute steps (30m / 1h / 1h30 / 2h / 2h30 / 3h) so it stays compact. The value
                    // shown on the thumb repeats the header above, keeping units obvious.
                    SliderWithValueLabel(
                        value = settings.oversleepThresholdMinutes.toFloat(),
                        onValueChange = { viewModel.updateOversleepThresholdMinutes(it.roundToInt()) },
                        valueRange = 30f..180f,
                        steps = 4,
                        valueLabel = oversleepLabel(settings.oversleepThresholdMinutes),
                        modifier = Modifier.fillMaxWidth()
                    )
                }


        

            // Seasonal Analysis - hemisphere override for the seasons used in circadian insights.
            // The default AUTO uses the device-timezone heuristic, travelers near the equator or on
            // the wrong side of a timezone boundary can pin the correct hemisphere here.
            if (showSeasonal) SettingSection(title = "Seasonal Analysis") {
                    Text(
                        text = "Seasons are detected from your timezone. If the app labels the wrong " +
                            "season for your location, set your hemisphere here.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HemisphereOverride.entries.forEach { override ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    haptics.tick()
                                    viewModel.updateHemisphereOverride(override)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.hemisphereOverride == override,
                                onClick = {
                                    haptics.tick()
                                    viewModel.updateHemisphereOverride(override)
                                }
                            )
                            Text(text = override.displayName, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }


        

            // Wind-Down Toolkit
            if (showWindDown) SettingSection(title = "Wind-Down Toolkit") {
                    Button(
                        onClick = onNavigateToBreathing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Breathing Exercise (4-7-8)")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onNavigateToCognitiveWindDown,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cognitive Dump")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onNavigateToADHDCooldown,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("ADHD Cooldown")
                    }
                }
            }
        }

        // Tracking
        if (showSensor || showRecovery || showSnore || showSleepTalk) item {
            SettingCategory(title = "Tracking", forceExpand = searchQuery.isNotBlank()) {

            // Tracking (sensor selection + standby control)
            // F-30: Sonar option hidden until ultrasonic acoustics are verified on physical hardware.
            if (showSensor) SettingSection(title = "Sensor Mode") {
                    Text(
                        text = "Accelerometer - phone on the bed, low battery usage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onNavigateToSensorTest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(dev.vic41148.somn.feature.settings.R.string.sensor_test_entry))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(4.dp))
                }


            // R2 Rest Mode, sick/injured nights stop counting: streak freezes, sick
            // nights leave baselines and correlations, Outlook switches to recovery copy.
            if (showRecovery) SettingSection(title = "Recovery") {
                    SettingToggle(
                        title = "Rest Mode",
                        checked = settings.restModeSince != null,
                        onCheckedChange = { viewModel.setRestMode(it) }
                    )
                    Text(
                        text = if (settings.restModeSince != null) {
                            "On. Nights logged now will not move your streak or baselines. " +
                                "Turn it off when you are back and counting resumes."
                        } else {
                            "Turn on while sick or injured so bad nights do not poison " +
                                "your streak, baselines, or correlations."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // Spec §6.6: the gamification kill-switch. Off hides streaks,
                    // rings and badges everywhere, raw stage/duration data stays.
                    SettingToggle(
                        title = "Show streaks and scores",
                        checked = settings.showStreaksScores,
                        onCheckedChange = { viewModel.updateShowStreaksScores(it) }
                    )
                    Text(
                        text = "Off shows just your sleep times and stages, no streak, " +
                            "no rings, no badges. For nights when any score feels like pressure.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // Wind-down nudge: fires 45 min before your own revealed bedtime,
                    // never at a fixed hour. Silent until enough nights reveal the window.
                    SettingToggle(
                        title = "Wind-down reminder",
                        checked = settings.windDownReminder,
                        onCheckedChange = { viewModel.updateWindDownReminder(it) }
                    )
                    Text(
                        text = "A gentle nudge before your usual bedtime. No scores, " +
                            "no streaks, and never while Rest Mode is on.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }


            // Anti-Snore Nudge
            if (showSnore) SettingSection(title = "Anti-Snore Nudge") {
                    SettingToggle(
                        title = "Vibrate on Snoring",
                        checked = settings.snoreNudgeEnabled,
                        onCheckedChange = { viewModel.updateSnoreNudgeEnabled(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.mic_sensitivity_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.mic_sensitivity_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val offsetInt = settings.micSensitivityOffsetDb.toInt().coerceIn(-6, 6)
                    SliderWithValueLabel(
                        value = offsetInt.toFloat(),
                        onValueChange = { viewModel.updateMicSensitivityOffsetDb(it.toInt().toFloat()) },
                        valueRange = -6f..6f,
                        steps = 11,
                        valueLabel = stringResource(
                            dev.vic41148.somn.feature.settings.R.string.mic_sensitivity_value,
                            if (offsetInt > 0) "+$offsetInt" else "$offsetInt"
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }


            // Sleep-talk recording retention. These clips are the most sensitive thing the app
            // stores, so the retention window is surfaced here rather than buried in a backup screen.
            if (showSleepTalk) SettingSection(title = "Sleep-Talk Recordings") {
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.save_audio_clips_title),
                        checked = settings.saveAudioClips,
                        onCheckedChange = { viewModel.updateSaveAudioClips(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.save_audio_clips_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(modifier = Modifier.padding(start = 16.dp)) {
                        Column {
                            SettingToggle(
                                title = stringResource(dev.vic41148.somn.feature.settings.R.string.record_talk_anomaly_title),
                                checked = settings.recordTalkAnomalyClips,
                                onCheckedChange = { viewModel.updateRecordTalkAnomalyClips(it) },
                                enabled = settings.saveAudioClips
                            )
                            Text(
                                text = stringResource(dev.vic41148.somn.feature.settings.R.string.record_talk_anomaly_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val retentionDays = settings.clipRetentionDays
                    Text(
                        text = "Somn saves a short audio clip when it detects you talking in your sleep. " +
                            "Set this to \"keep forever\" only if you want them to stay on the device indefinitely.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SliderWithValueLabel(
                        value = retentionDays.toFloat(),
                        onValueChange = { viewModel.updateClipRetentionDays(it.toInt()) },
                        // 0 is the "keep forever" sentinel, so the slider's floor doubles as the opt-out.
                        valueRange = 0f..30f,
                        steps = 29,
                        valueLabel = if (retentionDays <= 0) "Kept until you delete them" else
                            "Deleted after $retentionDays day${if (retentionDays == 1) "" else "s"}",
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedButton(
                        onClick = { confirmingClipDeletion = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Delete all recordings now")
                    }

                    if (confirmingClipDeletion) {
                        AlertDialog(
                            onDismissRequest = { confirmingClipDeletion = false },
                            title = { Text("Delete all recordings?") },
                            text = {
                                Text(
                                    "Every sleep-talk audio clip on this device will be permanently " +
                                        "deleted. Your sleep history and the events themselves are kept - " +
                                        "only the audio goes. This cannot be undone."
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmingClipDeletion = false
                                    viewModel.deleteAllAudioClips()
                                }) {
                                    Text("Delete")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmingClipDeletion = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }
                }
            }
        }

        // Alarm
        if (showCaptcha || showWakeVerify || showSmartWake) item {
            SettingCategory(title = "Alarm", forceExpand = searchQuery.isNotBlank()) {

        

            // Alarm CAPTCHA
            if (showCaptcha) SettingSection(title = "Alarm CAPTCHA") {
                    val hasCameraPermission = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED


                    Text(
                        text = "Require a task to dismiss the morning alarm.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val tasks = listOf(
                        "math" to "Basic Math",
                        "shake" to "Physical Shake",
                        "sequence" to "Typed Sequence",
                        "qrcode" to "QR Code Scan",
                        "nfc" to "NFC Tag Tap"
                    )

                    tasks.forEach { (id, label) ->
                        val selected = settings.selectedCaptchaTaskId == id
                        val rowColor by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer
                            else Color.Transparent,
                            animationSpec = tween(180),
                            label = "captchaRowColor"
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(rowColor)
                                .clickable { viewModel.updateCaptchaTask(id) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { viewModel.updateCaptchaTask(id) }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    if (settings.selectedCaptchaTaskId == "qrcode") {
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (hasCameraPermission) showQrSetup = true
                                else launcher.launch(Manifest.permission.CAMERA)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors()
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (settings.qrCodeValue == null) "Set up QR Code" else "Update QR Code"
                            )
                        }
                        if (settings.qrCodeValue != null) {
                            Text(
                                text = "QR Code configured",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }

                    if (showQrSetup) {
                        QRSetupDialog(
                            onDismiss = { showQrSetup = false },
                            onScanSuccess = {
                                viewModel.updateQRCodeValue(it)
                                showQrSetup = false
                            }
                        )
                    }
                }


            // Wake-Up Verification (WAKE-01/02)
            if (showWakeVerify) SettingSection(title = "Wake-Up Verification") {
                    SettingToggle(
                        title = "Confirm You Are Awake",
                        checked = settings.wakeVerificationEnabled,
                        onCheckedChange = { viewModel.updateWakeVerificationEnabled(it) }
                    )
                    if (settings.wakeVerificationEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        SliderWithValueLabel(
                            value = settings.wakeVerificationWindowSeconds.toFloat(),
                            onValueChange = { viewModel.updateWakeVerificationWindowSeconds(it.toInt()) },
                            valueRange = 5f..60f,
                            steps = 10,
                            valueLabel = "${settings.wakeVerificationWindowSeconds}s to confirm",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

            if (showSmartWake) {
                SettingSection(title = stringResource(dev.vic41148.somn.feature.settings.R.string.smart_wake_section_title)) {
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.smart_wake_enabled_title),
                        checked = settings.smartWakeEnabled,
                        onCheckedChange = { viewModel.updateSmartWakeEnabled(it) }
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.smart_wake_enabled_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (settings.smartWakeEnabled) {
                    SmartWakeSensitivitySection(
                        threshold = settings.smartWakeMinMagnitude,
                        onThresholdChange = { viewModel.updateSmartWakeMinMagnitude(it) }
                    )
                }
                PhonePlacementSection(
                    placement = settings.phonePlacement,
                    onPlacementChange = { viewModel.updatePhonePlacement(it) }
                )
            }

            }
        }

        // Appearance
        if (showAppearance || showHaptics) item {
            SettingCategory(title = "Appearance", forceExpand = searchQuery.isNotBlank()) {

            // Appearance (THEME-01)
            if (showAppearance) SettingSection(title = "Interface") {
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.language),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val languageOptions = listOf("en" to "English", "ru" to "Русский", "ko" to "한국어")
                    val currentLanguage = LocalConfiguration.current.locales[0].language
                    val selectedLanguage = if (currentLanguage in listOf("ru", "ko")) currentLanguage else "en"
                    dev.vic41148.somn.core.ui.components.AdaptiveSegmentedSelector(
                        options = languageOptions,
                        selectedOption = languageOptions.firstOrNull { it.first == selectedLanguage } ?: languageOptions.first(),
                        labelFor = { it.second },
                        onSelect = { (tag, _) ->
                            haptics.tick()
                            AppCompatDelegate.setApplicationLocales(
                                LocaleListCompat.forLanguageTags(tag)
                            )
                            // Widgets render from the app locale; refresh them now instead
                            // of leaving stale-language cards until the next update tick.
                            WidgetRefresher.notifyAll(context)
                        }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.time_format),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    dev.vic41148.somn.core.ui.components.AdaptiveSegmentedSelector(
                        options = dev.vic41148.somn.core.domain.model.TimeFormatPreference.entries,
                        selectedOption = settings.timeFormatPreference,
                        labelFor = { pref ->
                            stringResource(
                                when (pref) {
                                    dev.vic41148.somn.core.domain.model.TimeFormatPreference.SYSTEM ->
                                        dev.vic41148.somn.feature.settings.R.string.time_format_system
                                    dev.vic41148.somn.core.domain.model.TimeFormatPreference.TWELVE_HOUR ->
                                        dev.vic41148.somn.feature.settings.R.string.time_format_12h
                                    dev.vic41148.somn.core.domain.model.TimeFormatPreference.TWENTY_FOUR_HOUR ->
                                        dev.vic41148.somn.feature.settings.R.string.time_format_24h
                                }
                            )
                        },
                        onSelect = { pref ->
                            haptics.tick()
                            viewModel.updateTimeFormatPreference(pref)
                        }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Theme",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    dev.vic41148.somn.core.ui.components.AdaptiveSegmentedSelector(
                        options = ThemeMode.entries,
                        selectedOption = settings.themeMode,
                        labelFor = { mode -> themeLabel(mode) },
                        onSelect = { mode ->
                            haptics.tick()
                            viewModel.updateThemeMode(mode)
                        }
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggle(
                        title = "Match My Wallpaper",
                        checked = settings.useDynamicColor,
                        onCheckedChange = { viewModel.updateUseDynamicColor(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_readiness_today),
                        checked = settings.showReadinessCard,
                        onCheckedChange = { viewModel.updateShowReadinessCard(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_readiness_today_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_this_week),
                        checked = settings.showHomeThisWeek,
                        onCheckedChange = { viewModel.updateShowHomeThisWeek(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_weekly_rhythm),
                        checked = settings.showHomeWeeklyRhythm,
                        onCheckedChange = { viewModel.updateShowHomeWeeklyRhythm(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_sleep_debt),
                        checked = settings.showHomeSleepDebt,
                        onCheckedChange = { viewModel.updateShowHomeSleepDebt(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_wind_down),
                        checked = settings.showHomeWindDown,
                        onCheckedChange = { viewModel.updateShowHomeWindDown(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_smart_alarm),
                        checked = settings.showHomeSmartAlarm,
                        onCheckedChange = { viewModel.updateShowHomeSmartAlarm(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.home_card_diary),
                        checked = settings.showHomeDiary,
                        onCheckedChange = { viewModel.updateShowHomeDiary(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.dock_bubble_on_press),
                        checked = settings.dockBubbleOnPress,
                        onCheckedChange = { viewModel.updateDockBubbleOnPress(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.dock_bubble_on_press_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }


            // Haptics - app-wide feedback master switch with intensity, a live preview so the user can
            // feel the current combo without triggering a real event, and a note when the system-level
            // toggle would mute some effects. Near the top because it affects the whole app, not a
            // single feature.
            if (showHaptics) SettingSection(title = "Haptics") {
                    SettingToggle(
                        title = "Haptic Feedback",
                        checked = settings.hapticsEnabled,
                        onCheckedChange = { viewModel.updateHapticsEnabled(it) }
                    )
                    Text(
                        text = "Feel a tap for toggles, confirmations, and completed background tasks.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!systemTouchFeedbackEnabled && settings.hapticsEnabled) {
                        Text(
                            text = "System touch feedback is off - some effects may be muted. " +
                                "Fix in phone settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    if (settings.hapticsEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Intensity",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        dev.vic41148.somn.core.ui.components.AdaptiveSegmentedSelector(
                            options = HapticsIntensity.entries,
                            selectedOption = settings.hapticsIntensity,
                            labelFor = { intensity -> intensity.label },
                            onSelect = { intensity ->
                                haptics.tick()
                                viewModel.updateHapticsIntensity(intensity)
                            }
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = { haptics.preview() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Tap to feel it")
                        }
                    }
                }
            }
        }

        // Health
        if (showHealth || showCycleSection) item {
            SettingCategory(title = "Health", forceExpand = searchQuery.isNotBlank()) {

        

            // Health Connect (HEALTH-01..04)
            if (showHealth) SettingSection(title = "Health Connect") {
                    val lifecycleOwner = LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner) {
                        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                viewModel.refreshHealthConnectStatus()
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }
                    val healthConnectContract = remember(viewModel) { viewModel.healthConnectPermissionsContract() }
                    val permissionLauncher = rememberLauncherForActivityResult(
                        contract = healthConnectContract
                    ) {
                        viewModel.refreshHealthConnectStatus()
                    }

                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_sync_title),
                        checked = settings.healthConnectEnabled,
                        onCheckedChange = { viewModel.updateHealthConnectEnabled(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.free_running_schedule_title),
                        checked = settings.freeRunningSchedule,
                        onCheckedChange = { viewModel.updateFreeRunningSchedule(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.free_running_schedule_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.caffeine_smoker_title),
                        checked = settings.caffeineSmoker,
                        onCheckedChange = { viewModel.updateCaffeineSmoker(it) }
                    )
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.hormonal_contraception_title),
                        checked = settings.hormonalContraception,
                        onCheckedChange = { viewModel.updateHormonalContraception(it) }
                    )

                    if (settings.healthConnectEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))

                        val (statusText, statusColor) = when (settings.healthConnectStatus) {
                            HealthConnectStatus.AUTHORIZED -> stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_status_connected) to MaterialTheme.colorScheme.primary
                            HealthConnectStatus.NOT_AUTHORIZED -> stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_status_not_authorized) to MaterialTheme.colorScheme.error
                            HealthConnectStatus.UPDATE_REQUIRED -> stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_update_required) to MaterialTheme.colorScheme.error
                            HealthConnectStatus.UNAVAILABLE -> stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_status_not_installed) to MaterialTheme.colorScheme.error
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor
                        )

                        if (settings.healthConnectStatus == HealthConnectStatus.NOT_AUTHORIZED) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = { permissionLauncher.launch(viewModel.healthConnectRequiredPermissions) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_connect_action))
                            }
                        }

                        // 3.4: sleep-only grant is connected; vitals/activity are a
                        // separate optional request the user can refuse freely.
                        if (settings.healthConnectStatus == HealthConnectStatus.AUTHORIZED &&
                            !settings.healthConnectOptionalGranted
                        ) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_vitals_optional_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = { permissionLauncher.launch(viewModel.healthConnectOptionalPermissions) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors()
                            ) {
                                Text(stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_enable_vitals_action))
                            }
                        }

                        if (settings.healthConnectStatus == HealthConnectStatus.AUTHORIZED ||
                            settings.healthConnectStatus == HealthConnectStatus.NOT_AUTHORIZED
                        ) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    val opened = runCatching {
                                        context.startActivity(healthConnectSettingsIntent(context))
                                    }.isSuccess
                                    if (!opened) {
                                        runCatching { context.startActivity(healthConnectAppDetailsIntent()) }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors()
                            ) {
                                Text(stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_open_settings_action))
                            }
                        }

                        if (settings.healthConnectStatus == HealthConnectStatus.UPDATE_REQUIRED) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    val opened = runCatching {
                                        context.startActivity(healthConnectUpdateIntent())
                                    }.isSuccess
                                    if (!opened) {
                                        runCatching { context.startActivity(healthConnectAppDetailsIntent()) }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_update_required_action))
                            }
                        }

                        // HEALTH-04: HealthConnectSync skips a session whenever another source
                        // already wrote overlapping sleep data (dedup), and that skip is permanent - the
                        // session's healthConnectRecordId stays null forever, so it would otherwise never be
                        // surfaced anywhere. This count also includes sessions simply not synced yet, so
                        // it is worded as "haven't reached" rather than claiming they were all dedup-skipped.
                        if (settings.healthConnectStatus == HealthConnectStatus.AUTHORIZED && settings.healthConnectUnsyncedCount > 0) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (settings.healthConnectUnsyncedCount == 1)
                                    stringResource(dev.vic41148.somn.feature.settings.R.string.health_connect_unsynced_one)
                                else
                                    stringResource(
                                        dev.vic41148.somn.feature.settings.R.string.health_connect_unsynced_many,
                                        settings.healthConnectUnsyncedCount
                                    ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }


            // R5: menopause check-in lives here so the peri/meno stages Somn already
            // models get Oura's questionnaire mechanic as pure UI over prefs.
            if (showCycleSection) SettingSection(title = "Cycle & hormones") {
                if (profile?.showMenopauseFeatures == true) {
                        Text(
                            text = "Menopause check-in: 10 questions on how symptoms have " +
                                "bothered you the last 2 weeks, with an honest read at the end.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onNavigateToMenoSurvey) {
                            Text(
                                if (menoAnswers != null) "Review check-in"
                                else "Start check-in"
                            )
                        }
                    }
                }
            }
        }

        // Data
        if (showPrivacy || showExport || showNas || showDeleteData) item {
            SettingCategory(title = "Data", forceExpand = searchQuery.isNotBlank()) {
        
        

            if (showPrivacy) SettingSection(title = stringResource(dev.vic41148.somn.feature.settings.R.string.privacy_section)) {
                    SettingToggle(
                        title = stringResource(dev.vic41148.somn.feature.settings.R.string.allow_sleep_detail_screenshots),
                        checked = settings.allowSleepDetailScreenshots,
                        onCheckedChange = { viewModel.updateAllowSleepDetailScreenshots(it) }
                    )
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.allow_sleep_detail_screenshots_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

            // Data export / backup / import is the one section that outgrew a card - pushing ~6 URLs,
            // file pickers and destructive actions into a single scrolling group. Moved to its own
            // screen, this row is just the pointer.
            if (showExport) SettingSection(title = "Data Export & Backup") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(onClick = onNavigateToDataExport)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Backup, restore, export & import",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Backups, recovery key, CSV/JSON export, Sleep as Android import",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }


        

            // NAS / Self-Hosted Backup
            if (showNas) SettingSection(title = "NAS Sync (Self-Hosted)") {
                    SettingToggle(
                        title = "Enable NAS Sync",
                        checked = settings.nasEnabled,
                        onCheckedChange = { viewModel.updateNasEnabled(it) }
                    )

                    if (settings.nasEnabled) {
                        Spacer(modifier = Modifier.height(12.dp))

                        // Protocol - WebDAV is the only transport NasProtocol defines (REL-05). Kept as a
                        // labelled read-only row rather than a one-option picker so adding a second
                        // transport later is a UI change, not a re-layout.
                        Text(
                            text = "Protocol",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "WebDAV",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "SMB and NFS support are planned for a future release.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // Host
                        OutlinedTextField(
                            value = nasHostInput,
                            onValueChange = {
                                nasHostDirty = true
                                nasHostInput = it
                                viewModel.updateNasHost(it)
                            },
                            label = { Text("Host / IP") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // Port + Path row. The port field keeps a local string state so clearing it to type a new
                        // value does not snap it back to the default via the repository flow's emission.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = nasPortInput,
                                onValueChange = {
                                    nasPortDirty = true
                                    nasPortInput = it
                                    it.toIntOrNull()?.let { viewModel.updateNasPort(it) }
                                },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.weight(0.3f)
                            )
                            OutlinedTextField(
                                value = nasPathInput,
                                onValueChange = {
                                    nasPathDirty = true
                                    nasPathInput = it
                                    viewModel.updateNasPath(it)
                                },
                                label = { Text("Path") },
                                singleLine = true,
                                modifier = Modifier.weight(0.7f)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Transport security is an explicit switch, not something inferred from the port.
                        SettingToggle(
                            title = "Use HTTPS",
                            checked = settings.nasUseHttps,
                            onCheckedChange = { viewModel.updateNasUseHttps(it) }
                        )
                        if (!settings.nasUseHttps) {
                            Text(
                                text = "HTTPS is off. Credentials would be sent unencrypted, and the " +
                                    "connection will be refused by Android.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Username
                        OutlinedTextField(
                            value = nasUsernameInput,
                            onValueChange = {
                                nasUsernameDirty = true
                                nasUsernameInput = it
                                viewModel.updateNasUsername(it)
                            },
                            label = { Text("Username") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // Password - write-only: encrypted via Android Keystore, never read back (REL-06)
                        OutlinedTextField(
                            value = nasPasswordInput,
                            onValueChange = {
                                nasPasswordInput = it
                                viewModel.updateNasPassword(it)
                            },
                            label = { Text("Password") },
                            placeholder = { Text("Leave blank to keep existing") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // Test + Sync buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.testNasConnection(context) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.outlinedButtonColors()
                            ) {
                                Text("Test Connection")
                            }
                            Button(
                                onClick = { viewModel.triggerNasSync(context) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Sync Now")
                            }
                        }

                        // Minimal progress/completion feedback. Before this, Sync Now only
                        // produced a one-shot snackbar and the upload was invisible (K2/F4).
                        nasWorkInfo?.let { info ->
                            val failureReason = info.outputData.getString(
                                dev.vic41148.somn.core.data.backup.NasSyncWorker.KEY_FAILURE_REASON
                            )
                            val failureDetail = info.outputData.getString(
                                dev.vic41148.somn.core.data.backup.NasSyncWorker.KEY_FAILURE_DETAIL
                            )
                            val baseLabel = when (info.state) {
                                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Sync queued…"
                                WorkInfo.State.RUNNING -> "Syncing…"
                                WorkInfo.State.SUCCEEDED -> "Sync complete"
                                WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> when (failureReason) {
                                    dev.vic41148.somn.core.data.backup.NasSyncWorker.FAILURE_NO_PASSPHRASE ->
                                        stringResource(dev.vic41148.somn.feature.settings.R.string.nas_sync_failed_no_passphrase)
                                    dev.vic41148.somn.core.data.backup.NasSyncWorker.FAILURE_NO_CONFIG ->
                                        stringResource(dev.vic41148.somn.feature.settings.R.string.nas_sync_failed_incomplete_config)
                                    dev.vic41148.somn.core.data.backup.NasSyncWorker.FAILURE_LOCAL_BACKUP_FAILED ->
                                        stringResource(dev.vic41148.somn.feature.settings.R.string.nas_sync_failed_local_backup)
                                    dev.vic41148.somn.core.data.backup.NasSyncWorker.FAILURE_NAS_FAILED ->
                                        stringResource(dev.vic41148.somn.feature.settings.R.string.nas_sync_failed_nas)
                                    dev.vic41148.somn.core.data.backup.NasSyncWorker.FAILURE_LOCAL_AND_NAS_FAILED ->
                                        stringResource(dev.vic41148.somn.feature.settings.R.string.nas_sync_failed_local_and_nas)
                                    else ->
                                        stringResource(dev.vic41148.somn.feature.settings.R.string.nas_sync_failed_generic)
                                }
                                else -> null
                            }
                            // Stage/HTTP detail from the worker (P1-9), e.g. "PUT HTTP 500".
                            val label = if (baseLabel != null && !failureDetail.isNullOrBlank()) {
                                "$baseLabel ($failureDetail)"
                            } else {
                                baseLabel
                            }
                            if (label != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (info.state == WorkInfo.State.ENQUEUED ||
                                        info.state == WorkInfo.State.BLOCKED ||
                                        info.state == WorkInfo.State.RUNNING
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (info.state == WorkInfo.State.FAILED ||
                                            info.state == WorkInfo.State.CANCELLED
                                        ) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Uploads are encrypted with AES-256-GCM using a key derived from your "
                                + "recovery key, so they stay readable on a new device.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }


            // R2 per-category purge, Oura-style selective deletion without an account to
            // delete. Each category confirms separately, each reports through the shared
            // deletion status snackbar.
            if (showDeleteData) SettingSection(title = "Delete Data") {
                    OutlinedButton(
                        onClick = { confirmingHabitPurge = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear all habit logs")
                    }
                    if (confirmingHabitPurge) {
                        AlertDialog(
                            onDismissRequest = { confirmingHabitPurge = false },
                            title = { Text("Clear habit logs?") },
                            text = {
                                Text(
                                    "Every caffeine, alcohol, exercise, stress and medication " +
                                        "entry will be permanently deleted. Sleep sessions are kept. " +
                                        "This cannot be undone."
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmingHabitPurge = false
                                    viewModel.purgeHabitLogs()
                                }) {
                                    Text("Delete")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmingHabitPurge = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = { confirmingOldSessionPurge = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Delete sessions older than 90 days")
                    }
                    if (confirmingOldSessionPurge) {
                        AlertDialog(
                            onDismissRequest = { confirmingOldSessionPurge = false },
                            title = { Text("Delete old sessions?") },
                            text = {
                                Text(
                                    "Completed sessions older than 90 days will be permanently " +
                                        "deleted, with their audio clips, epochs and vitals. " +
                                        "This cannot be undone."
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmingOldSessionPurge = false
                                    viewModel.purgeOldSessions()
                                }) {
                                    Text("Delete")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmingOldSessionPurge = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = { confirmingFullWipe = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Delete everything")
                    }
                    if (confirmingFullWipe) {
                        AlertDialog(
                            onDismissRequest = { confirmingFullWipe = false },
                            title = { Text("Delete everything?") },
                            text = {
                                Text(
                                    "Every sleep session, habit log, tag, recording, and setting " +
                                        "on this device will be permanently deleted. Somn restarts " +
                                        "as a fresh install. This cannot be undone."
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmingFullWipe = false
                                    viewModel.wipeEverything(context)
                                }) {
                                    Text(
                                        "Delete everything",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmingFullWipe = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }
                }
            }
        }

        // About
        if (showAbout || showExperimental || showUpdates) item {
            SettingCategory(title = "About", forceExpand = searchQuery.isNotBlank()) {

            // About
            if (showAbout) SettingSection(title = "About") {
                    Image(
                        painter = painterResource(
                            id = dev.vic41148.somn.core.ui.R.drawable.img_somn_logotype_mask
                        ),
                        contentDescription = settingsText("Somn logo"),
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(
                            MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(8.dp))
                    val noCredentialMsg = stringResource(
                        dev.vic41148.somn.feature.settings.R.string.app_lock_no_credential
                    )
                    var appLockWarning by remember { mutableStateOf<String?>(null) }
                    SettingToggle(
                        title = "Lock Somn on start",
                        checked = settings.appLockEnabled,
                        onCheckedChange = { wantEnabled ->
                            if (!wantEnabled) {
                                appLockWarning = null
                                viewModel.updateAppLockEnabled(false)
                            } else {
                                val authMask = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                                        androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                                } else {
                                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                                        androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                                }
                                val ok = androidx.biometric.BiometricManager.from(context)
                                    .canAuthenticate(authMask) ==
                                    androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
                                if (ok) {
                                    appLockWarning = null
                                    viewModel.updateAppLockEnabled(true)
                                } else {
                                    appLockWarning = noCredentialMsg
                                }
                            }
                        }
                    )
                    appLockWarning?.let { warning ->
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Text(
                        text = "Ask for biometrics or the device PIN before showing your sleep " +
                            "data. Tracking, alarms, and backups keep running while locked.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(onClick = onNavigateToLicenses)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Open source licenses",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Every bundled library and its license",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(8.dp))
                    CrashLogRow(context = context)
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(8.dp))
                    DiagnosticLogRow(context = context)
                }


        

            // Experimental: YAMNet audio classification (Task 14, AUDIO-01)
            if (showExperimental) SettingSection(title = "Experimental") {
                    val yamnetState by viewModel.yamnetModelState.collectAsState()

                    // Toggling ON is consent-gated: with the model already verified on disk it turns on
                    // immediately, otherwise the download consent dialog is raised first.
                    SettingToggle(
                        title = "ML Audio Classification (YAMNet)",
                        checked = settings.yamnetClassificationEnabled,
                        onCheckedChange = { viewModel.onYamnetToggle(it) }
                    )

                    when (val state = yamnetState) {
                        is SettingsViewModel.YamnetModelState.Idle -> {
                            // Enabling the toggle above moves us to ConfirmingDownload. This hint covers
                            // the leftover setting on a fresh install whose model was never downloaded.
                            if (settings.yamnetClassificationEnabled) {
                                Text(
                                    text = "Model not downloaded yet - switch it off and on to download.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        is SettingsViewModel.YamnetModelState.ConfirmingDownload -> {
                            AlertDialog(
                                onDismissRequest = { viewModel.dismissYamnetModelDialog() },
                                title = { Text("Download ML model?") },
                                text = {
                                    Text(
                                        "This downloads the ~4 MB YAMNet audio model once over the " +
                                            "internet (HTTPS, checksum-verified, open-source Apache-2.0). " +
                                            "It then runs entirely " +
                                            "on-device - audio never leaves your phone."
                                    )
                                },
                                confirmButton = {
                                    TextButton(onClick = { viewModel.confirmYamnetDownload() }) {
                                        Text("Download")
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { viewModel.dismissYamnetModelDialog() }) {
                                        Text("Not now")
                                    }
                                }
                            )
                        }
                        is SettingsViewModel.YamnetModelState.Downloading -> {
                            Column(modifier = Modifier.padding(top = 8.dp)) {
                                LinearProgressIndicator(
                                    progress = { state.progress ?: 0f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Downloading model...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        is SettingsViewModel.YamnetModelState.Error -> {
                            Column(modifier = Modifier.padding(top = 8.dp)) {
                                Text(
                                    text = "Model download failed: ${state.message}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                TextButton(onClick = { viewModel.confirmYamnetDownload() }) {
                                    Text("Retry")
                                }
                            }
                        }
                        is SettingsViewModel.YamnetModelState.Ready -> {
                            // Model on disk - toggle alone is the whole surface.
                        }
                    }
                }


            // Updates (OTA)
            if (showUpdates)
                UpdatesSection(
                    onNavigateToUpdates = onNavigateToUpdates,
                    onNavigateToBackupSetup = onNavigateToDataExport
                )
            }
        }

        // About - version comes from the installed package (PackageInfo) so it always matches the
        // channel actually installed (0.1.2 vs 0.1.2-store and future releases), never a stale
        // hardcoded constant.
        // Footers stay out of search results, they are version furniture, not settings.
        if (searchTrimmed.isBlank()) item {
            // PackageManager is binder IPC: resolving it during composition would hitch
            // the tab animation, so the footer fills in a frame later.
            val appVersion by produceState(initialValue = "") {
                value = withContext(Dispatchers.IO) {
                    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                        .getOrNull() ?: ""
                }
            }
            Text(
                text = "Somn v$appVersion",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (searchTrimmed.isBlank()) item {
            Text(
                text = "Open source • Privacy first • No subscriptions",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (searchTrimmed.isNotBlank() && !anySectionVisible) {
            item {
                Text(
                    text = "No settings match \"$searchTrimmed\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    }
}

@Composable
internal fun SettingSection(
    title: String,
    content: @Composable () -> Unit
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedCard(shape = RoundedCornerShape(20.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                content()
            }
        }
    }
}

/**
 * One broad settings category holding several [SettingSection]s under their
 * own headings. Rests collapsed, an active search forces matches open.
 */
@Composable
internal fun SettingCategory(
    title: String,
    forceExpand: Boolean = false,
    content: @Composable () -> Unit
) {
    // Categories rest collapsed, an active search forces matches open.
    var expanded by remember { mutableStateOf(false) }
    val open = expanded || forceExpand
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(
                    onClickLabel = if (open) "Collapse $title" else "Expand $title",
                    role = Role.Button
                ) { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
        AnimatedVisibility(
            visible = open,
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
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(modifier = Modifier.height(4.dp))
                content()
            }
        }
    }
}

/**
 * An M3 [Slider] with a live value callout floating above the thumb - replaces the old "label
 * line above the slider" pattern, which read as two separate controls. Slot above the track is a
 * fixed-height strip, the callout centers itself on the thumb via the same geometry the slider
 * uses (thumb travels between one thumb-radius inset and width-inset).
 */
@Composable
private fun SliderWithValueLabel(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    valueLabel: String,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val thumbRadius = with(density) { 10.dp.toPx() }
    val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start))
        .coerceIn(0f, 1f)

    var stripWidthPx by remember { mutableIntStateOf(0) }
    var labelWidthPx by remember { mutableIntStateOf(0) }

    val haptics = LocalHaptics.current
    var lastHapticTickValue by remember { mutableFloatStateOf(value) }
    val stepSize = (valueRange.endInclusive - valueRange.start) / (steps + 1)

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp)
                .onSizeChanged { stripWidthPx = it.width },
            contentAlignment = Alignment.BottomStart
        ) {
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .onSizeChanged {
                        labelWidthPx = it.width
                    }
                    .offset {
                        val travelPx = stripWidthPx - 2f * thumbRadius
                        val x = (thumbRadius + fraction * travelPx - labelWidthPx / 2f)
                            .coerceIn(0f, (stripWidthPx - labelWidthPx).coerceAtLeast(0).toFloat())
                        IntOffset(x.roundToInt(), 0)
                    }
            )
        }
        Slider(
            value = value,
            onValueChange = { newValue ->
                // Physical-image haptics: one subtle tick each time the drag crosses a step stop,
                // so scrubbing between discrete options feels stepped, not continuous.
                if (abs(newValue - lastHapticTickValue) >= stepSize) {
                    lastHapticTickValue = newValue
                    haptics.tick()
                }
                onValueChange(newValue)
            },
            valueRange = valueRange,
            steps = steps,
            modifier = Modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

@Composable
private fun ProfileOptionCard(
    title: String,
    description: String? = null,
    selected: Boolean,
    onClick: () -> Unit
) {
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (selected)
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingToggle(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    val haptics = LocalHaptics.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            // Only the Switch itself was clickable - the label row did nothing, so a tap aimed at
            // the (wide) title silently missed. Make the whole row a toggle with a Switch role so
            // TalkBack reads the switch state and both access paths toggle the same setting.
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = {
                    haptics.tick()
                    onCheckedChange(it)
                }
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(16.dp))
        // Visual-only switch - the Row's toggleable owns the interaction so row and switch share
        // one click target instead of fighting for the same tap.
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}

private val HapticsIntensity.label: String
    get() = when (this) {
        HapticsIntensity.LIGHT -> "Light"
        HapticsIntensity.STANDARD -> "Standard"
        HapticsIntensity.STRONG -> "Strong"
    }

// Theme labels come from resources, not the shared string map: "Light" is both a theme
// and a haptics intensity, and the map could only hold one of the two readings.
@Composable
private fun themeLabel(mode: ThemeMode): String = stringResource(
    when (mode) {
        ThemeMode.SYSTEM -> dev.vic41148.somn.feature.settings.R.string.theme_system
        ThemeMode.LIGHT -> dev.vic41148.somn.feature.settings.R.string.theme_light
        ThemeMode.DARK -> dev.vic41148.somn.feature.settings.R.string.theme_dark
    }
)

// Oversleep pill labels: compact enough to stay single-line inside a six-way split on a 411dp
// screen, but with units so the row reads like the battery one yet stays self-explanatory.
// "1h30" = 1h 30m (minutes are the unit across the whole section, per the header above it).
private fun oversleepLabel(minutes: Int): String = when (minutes) {
    30 -> "30m"
    60 -> "1h"
    90 -> "1h30"
    120 -> "2h"
    150 -> "2h30"
    180 -> "3h"
    else -> "${minutes}m"
}
