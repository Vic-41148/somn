package dev.vic41148.somn.feature.tracking.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import dev.vic41148.somn.core.ui.theme.SomnMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Nightlight
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import dev.vic41148.somn.core.ui.theme.DebtMild
import dev.vic41148.somn.core.ui.theme.DebtModerate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.DebtLevel
import dev.vic41148.somn.core.domain.model.SleepDebt
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.cappedDurationMinutes
import dev.vic41148.somn.core.domain.usecase.sessionDisplayMetrics
import dev.vic41148.somn.core.domain.usecase.ReadinessResult
import dev.vic41148.somn.core.domain.usecase.assessReadiness
import dev.vic41148.somn.core.domain.usecase.buildOutlook
import dev.vic41148.somn.core.domain.usecase.TonightNeedUseCase
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import android.text.format.DateFormat
import dev.vic41148.somn.core.ui.localization.formatClock
import dev.vic41148.somn.core.ui.localization.resolve24h
import dev.vic41148.somn.feature.tracking.R
import dev.vic41148.somn.core.domain.usecase.summarizeSessions
import dev.vic41148.somn.core.domain.usecase.weeklyRhythm
import dev.vic41148.somn.core.ui.components.Hypnogram
import dev.vic41148.somn.core.ui.components.MetricChip
import dev.vic41148.somn.core.ui.components.PillRow
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.SleepScoreRing
import dev.vic41148.somn.core.ui.components.StatRing
import dev.vic41148.somn.core.ui.theme.readinessColor
import dev.vic41148.somn.core.ui.theme.scoreColor
import dev.vic41148.somn.feature.habits.HabitViewModel
import dev.vic41148.somn.feature.tracking.SleepTrackingViewModel
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import dev.vic41148.somn.feature.tracking.service.TrackingState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToTracking: () -> Unit,
    onNavigateToMorningReview: (Long) -> Unit,
    onNavigateToSessionDetail: (Long) -> Unit = {},
    onNavigateToDebt: () -> Unit = {},
    onNavigateToTrends: () -> Unit = {},
    onNavigateToWindDown: () -> Unit = {},
    onNavigateToAlarms: () -> Unit = {},
    viewModel: SleepTrackingViewModel = hiltViewModel(),
    habitViewModel: HabitViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val trackingState by viewModel.trackingState.collectAsState()
    val trackingMode by viewModel.trackingMode.collectAsState()
    // Diary block state, collected up here so the widget tap-through effect and
    // the Moon button below can guard sensor starts before the Diary card renders.
    val diaryStart by viewModel.diaryStartMillis.collectAsState()
    val diaryPendingStop by viewModel.diaryPendingStopMillis.collectAsState()
    val isSavingDiary by viewModel.isSavingDiary.collectAsState()
    val diaryBlockActive = diaryStart != null || diaryPendingStop != null
    var currentDateKey by remember { mutableStateOf(java.time.LocalDate.now()) }
    var currentHour by remember {
        mutableIntStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY))
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val now = java.time.LocalDate.now()
                if (currentDateKey != now) currentDateKey = now
                val nowHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                if (currentHour != nowHour) currentHour = nowHour
                habitViewModel.refreshDate(now)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000L)
            val now = java.time.LocalDate.now()
            if (currentDateKey != now) {
                currentDateKey = now
                habitViewModel.refreshDate(now)
            }
            val nowHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            if (currentHour != nowHour) currentHour = nowHour
        }
    }
    // Home-screen widget tap-through (SleepTrackingService.EXTRA_START_TRACKING): one-tap
    // sleep with moon defaults, then land on tracking. Consumed immediately so warm intents
    // and recompositions never double-start; MainActivity already drops this extra until
    // onboarding completes, so this only runs on the real Home.
    val activity = context as? ComponentActivity
    LaunchedEffect(activity?.intent, trackingState) {
        val intent = activity?.intent ?: return@LaunchedEffect
        if (intent.getBooleanExtra(SleepTrackingService.EXTRA_START_TRACKING, false)) {
            intent.removeExtra(SleepTrackingService.EXTRA_START_TRACKING)
            // Widget tap-through onto an open diary block: the ViewModel re-checks
            // persisted values before starting sensors, and Home must not navigate
            // to a tracking screen that never started.
            if (trackingState == TrackingState.IDLE && !diaryBlockActive) {
                viewModel.startTracking(context, mode = null)
                onNavigateToTracking()
            }
        }
    }
    val lastSession by viewModel.lastSession.collectAsState()
    val lastScore by viewModel.lastScore.collectAsState()
    val lastSessionEpochs by viewModel.lastSessionEpochs.collectAsState()
    val lastSessionAudioCount by viewModel.lastSessionAudioCount.collectAsState()
    val phonePlacement by viewModel.phonePlacement.collectAsState()
    val recentSessions by viewModel.recentSessions.collectAsState()
    val readinessVitals by viewModel.readinessVitals.collectAsState()
    val readinessActivity by viewModel.readinessActivity.collectAsState()
    val sleepDebt by habitViewModel.sleepDebt.collectAsState()
    /** Spec §6.6: off hides every score ring and streak on this screen, raw data stays. */
    val showScores by viewModel.showStreaksScores.collectAsState()
    val showHomeThisWeek by viewModel.showHomeThisWeek.collectAsState()
    val showHomeWeeklyRhythm by viewModel.showHomeWeeklyRhythm.collectAsState()
    val showHomeSleepDebt by viewModel.showHomeSleepDebt.collectAsState()
    val showHomeWindDown by viewModel.showHomeWindDown.collectAsState()
    val showHomeSmartAlarm by viewModel.showHomeSmartAlarm.collectAsState()
    val showHomeDiary by viewModel.showHomeDiary.collectAsState()
    /** Spec §5 Smart Alarm card. */
    val alarms by viewModel.alarms.collectAsState()
    // Morning verdict, the same inputs as the History header plus vitals, so numbers agree.
    // restModeSince excludes sick nights from every baseline (R2 Rest Mode).
    val restModeSince by viewModel.restModeSince.collectAsState()
    val restMode = restModeSince != null
    val locale = LocalConfiguration.current.locales[0]
    val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
    val use24h = resolve24h(timeFormatPref, locale, DateFormat.is24HourFormat(context))
    val targetSleepMinutes by viewModel.targetSleepMinutes.collectAsState()
    val readiness = remember(locale, recentSessions, sleepDebt, readinessVitals, readinessActivity, restModeSince, targetSleepMinutes, showScores, currentDateKey, currentHour) {
        assessReadiness(
            recentSessions,
            sleepDebt,
            readinessVitals,
            activity = readinessActivity,
            excludeSinceMillis = restModeSince,
            locale = locale,
            targetSleepMinutes = targetSleepMinutes,
            showScores = showScores
        )
    }
    // Outlook sentence, strongest settled correlation + debt-plan hint, template-built.
    val recoveryPlan by habitViewModel.recoveryPlan.collectAsState()
    val correlationReport by habitViewModel.correlationReport.collectAsState()
    // R5: luteal coaching + widened debt hint inside the cycle's luteal window.
    val cycleCoaching by viewModel.cycleCoaching.collectAsState()
    val cycleCoachingText = cycleCoaching?.let { raw ->
        when {
            raw.startsWith("Luteal phase:") -> stringResource(R.string.tracking_home_cycle_luteal)
            raw.startsWith("Pre-menstruation:") -> stringResource(R.string.tracking_home_cycle_premenstrual)
            else -> raw
        }
    }
    val lutealExtra by viewModel.lutealExtraMinutes.collectAsState()
    val chronotypeMidpointMinutes by viewModel.chronotypeMidpointMinutes.collectAsState()
    val freeRunningSchedule by viewModel.freeRunningSchedule.collectAsState()
    // 4.12 F14: tonight's target estimate (personal need + debt plan + luteal - today's
    // naps - oversleep risk), computed before outlook so both lines always agree.
    val tonightNeedUseCase = remember { TonightNeedUseCase() }
    val tonightNeed = remember(recentSessions, recoveryPlan, targetSleepMinutes, lutealExtra, currentDateKey) {
        tonightNeedUseCase.tonightNeed(
            sessions = recentSessions,
            personalNeedMinutes = targetSleepMinutes,
            debtPlanExtraMinutes = recoveryPlan?.additionalMinutesPerNight ?: 0,
            lutealExtraMinutes = lutealExtra
        )
    }
    val twoProcessPrediction = remember(
        recentSessions, freeRunningSchedule, targetSleepMinutes, sleepDebt, currentDateKey, currentHour
    ) {
        dev.vic41148.somn.core.domain.usecase.TwoProcessAlertnessUseCase()
            .predict(
                sessions = recentSessions,
                freeRunning = freeRunningSchedule,
                zone = java.time.ZoneId.systemDefault(),
                targetSleepMinutes = targetSleepMinutes,
                sleepDebtMinutes = sleepDebt?.totalDebtMinutes ?: 0,
                nowMillis = System.currentTimeMillis(),
                maxAnchorAgeHours = 36
            )
    }
    val outlook = remember(
        locale, currentDateKey, currentHour, readiness, sleepDebt, correlationReport,
        tonightNeed, targetSleepMinutes, restMode, cycleCoachingText,
        readinessActivity, lastSession, chronotypeMidpointMinutes, twoProcessPrediction
    ) {
        val topInsight = correlationReport?.availableCorrelations
            ?.maxByOrNull { kotlin.math.abs(it.correlation) }?.insightFor(locale)
        val nowMillis = System.currentTimeMillis()
        val extraHint = (tonightNeed.targetMinutes - targetSleepMinutes).takeIf { it > 0 }
        buildOutlook(
            readiness = readiness,
            debt = sleepDebt,
            correlationInsight = topInsight,
            recoveryMinutesHint = extraHint,
            isMorning = dev.vic41148.somn.core.domain.usecase.isMorningBriefingHour(currentHour),
            restMode = restMode,
            cycleCoaching = cycleCoachingText,
            activity = readinessActivity,
            grogginessMinutes = dev.vic41148.somn.core.domain.usecase.inertiaWindowMinutes(lastSession, nowMillis),
            chronotypeMidpointMinutes = chronotypeMidpointMinutes,
            twoProcessPrediction = twoProcessPrediction,
            zone = java.time.ZoneId.systemDefault(),
            locale = locale
        )
    }

    // 7-day rollup for the rings, the same math the History header uses, so the numbers agree.
    val sessionIdsWithEpochs by viewModel.sessionIdsWithEpochs.collectAsState()
    val weekSummary = remember(recentSessions, sessionIdsWithEpochs, currentDateKey, restModeSince) {
        summarizeSessions(
            sessions = recentSessions,
            excludeSinceMillis = restModeSince,
            sessionIdsWithEpochs = sessionIdsWithEpochs,
            wakeWindow = currentDateKey.minusDays(6)..currentDateKey
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Header
        Text(
            text = stringResource(R.string.tracking_home_brand),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(homeGreetingRes(currentHour)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // REL-03: battery-optimization exemption re-check, OEM power managers can silently
        // revoke this after an OTA, which kills overnight tracking without any user-visible error.
        val isBatteryExempted by dev.vic41148.somn.core.ui.battery.BatteryExemptionState.isExempted.collectAsState()
        var batteryBannerDismissed by remember { mutableStateOf(false) }
        // Some OEMs (Samsung, Xiaomi, Huawei) enforce a separate "autostart" restriction on
        // top of standard battery optimization. The code exposes it as the gear icon, not a third row.
        val oemIntent = remember {
            dev.vic41148.somn.core.ui.battery.BatteryExemptionState.oemBackgroundRestrictionIntent(context)
        }
        AnimatedVisibility(
            visible = !isBatteryExempted && !batteryBannerDismissed,
            enter = SomnMotion.expandTop(),
            exit = SomnMotion.collapseTop()
        ) {
            Column {
                Spacer(modifier = Modifier.height(16.dp))
                // Compact single-row banner. This used to be a full SleepCard with three
                // stacked action rows (~300dp tall) that pushed the moon button and every
                // stat below the fold, a warning is glanceable, not a screen.
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    shape = MaterialTheme.shapes.large
                ) {
                    // M3 banner shape: text block first with full width, actions on their
                    // own row underneath. Side-by-side buttons squeezed the label into
                    // ellipsis ("Battery optimizati…"), which defeats a warning.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // The warning icon doubles as the OEM-settings entry point
                            // (Samsung / Xiaomi / Huawei enforce a separate autostart
                            // restriction): a fourth trailing action squeezed the label,
                            // so the gear lives here instead of in the action row.
                            if (oemIntent != null) {
                                IconButton(onClick = { context.startActivity(oemIntent) }) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = stringResource(R.string.tracking_home_device_settings),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.tracking_home_battery_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = stringResource(R.string.tracking_home_battery_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            IconButton(onClick = { batteryBannerDismissed = true }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.tracking_home_dismiss),
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = {
                                context.startActivity(
                                    dev.vic41148.somn.core.ui.battery.BatteryExemptionState.buildFixIntent(context)
                                )
                            }) {
                                Text(stringResource(R.string.tracking_home_battery_fix))
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Session type selector (SESS-01/02), only meaningful before a session starts.
        // Same expandable-card language as the habit sections, not a stock dropdown.
        var selectedSessionType by remember {
            mutableStateOf(dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP)
        }
        // Mic-off warning: audio events, snoring detection and YAMNet silently disappear
        // when RECORD_AUDIO is denied, so say so before starting and let the user decide.
        // Tracking itself still works from motion, so this never blocks the start (K6/F9).
        var showMicDialog by remember { mutableStateOf(false) }
        val micLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted && !diaryBlockActive) {
                viewModel.startTracking(context, trackingMode, selectedSessionType)
                onNavigateToTracking()
            }
        }
        AnimatedVisibility(visible = trackingState == TrackingState.IDLE, enter = fadeIn(), exit = fadeOut()) {
            val sleepKinds = dev.vic41148.somn.core.domain.model.SessionType.sleepKinds
            dev.vic41148.somn.core.ui.components.ExpandablePickerCard(
                title = stringResource(R.string.tracking_home_session_type),
                icon = Icons.Default.Nightlight,
                iconColor = MaterialTheme.colorScheme.primary,
                options = sleepKinds.map {
                    stringResource(sessionTypeLabelRes(it))
                },
                selectedIndex = sleepKinds.indexOf(selectedSessionType).coerceAtLeast(0),
                onSelect = {
                    selectedSessionType = sleepKinds[it]
                }
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Moon button, start tracking
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(160.dp)
                .clip(CircleShape)
                .background(
                    if (trackingState == TrackingState.TRACKING)
                        MaterialTheme.colorScheme.tertiaryContainer
                    else
                        MaterialTheme.colorScheme.primaryContainer
                )
                .clickable {
                    when (trackingState) {
                        // Start a new session and open the tracking screen. An open
                        // diary block wins: sensors never start on top of it (the
                        // hint under the Moon button says to finish it first).
                        TrackingState.IDLE -> {
                            if (!diaryBlockActive) {
                                val micGranted = ContextCompat.checkSelfPermission(
                                    context,
                                    android.Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (micGranted) {
                                    viewModel.startTracking(context, trackingMode, selectedSessionType)
                                    onNavigateToTracking()
                                } else {
                                    showMicDialog = true
                                }
                            }
                        }
                        // A session is running but this screen is showing (app relaunched, or the
                        // process was restarted while the FGS kept tracking). The moon becomes the
                        // re-entry point to the tracking screen, without this, a live foreground
                        // session has no in-app way back to the Wake Up button.
                        TrackingState.TRACKING -> onNavigateToTracking()
                        TrackingState.PAUSED -> Unit
                    }
                }
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.Nightlight,
                    contentDescription = stringResource(R.string.tracking_home_start),
                    modifier = Modifier.size(56.dp),
                    tint = if (trackingState == TrackingState.TRACKING)
                        MaterialTheme.colorScheme.onTertiaryContainer
                    else
                        MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        if (trackingState == TrackingState.TRACKING) R.string.tracking_home_tracking
                        else R.string.tracking_home_sleep
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (trackingState == TrackingState.TRACKING)
                        MaterialTheme.colorScheme.onTertiaryContainer
                    else
                        MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        if (diaryBlockActive && trackingState == TrackingState.IDLE) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.diary_block_blocks_tracking),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (showMicDialog) {
            AlertDialog(
                onDismissRequest = { showMicDialog = false },
                title = { Text(stringResource(R.string.tracking_home_mic_off_title)) },
                text = {
                    Text(
                        stringResource(R.string.tracking_home_mic_details)
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showMicDialog = false
                        micLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                    }) { Text(stringResource(R.string.tracking_home_allow_mic)) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showMicDialog = false
                        if (!diaryBlockActive) {
                            viewModel.startTracking(context, trackingMode, selectedSessionType)
                            onNavigateToTracking()
                        }
                    }) { Text(stringResource(R.string.tracking_home_continue_anyway)) }
                }
            )
        }

        Spacer(modifier = Modifier.height(40.dp))

        // Morning verdict, the prescription to Last Night's description. Sits above
        // it so the first thing a woken-up user reads is what today should look like.
        val showReadiness by viewModel.showReadinessCard.collectAsState()
        if (showReadiness) {
            MorningReadyCard(
                readiness = readiness,
                hasAnySessions = recentSessions.isNotEmpty(),
                restMode = restMode,
                isMorning = currentHour in 4..11,
                showScores = showScores,
                onRingClick = onNavigateToTrends
            )

            // Daily Outlook, one template-built sentence, morning vs evening variants.
            Spacer(modifier = Modifier.height(16.dp))
            SleepCard(title = stringResource(R.string.tracking_home_today)) {
                Text(
                    text = outlook,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                var showTonightBreakdown by remember { mutableStateOf(false) }
                Text(
                    text = stringResource(
                        R.string.tonight_need_estimate,
                        trackingDuration(tonightNeed.targetMinutes)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showTonightBreakdown = !showTonightBreakdown }
                )
                AnimatedVisibility(visible = showTonightBreakdown, enter = fadeIn(), exit = fadeOut()) {
                    val parts = buildList {
                        add(stringResource(R.string.tracking_home_tonight_goal, trackingDuration(tonightNeed.personalNeedMinutes)))
                        if (tonightNeed.debtPlanExtraMinutes > 0) {
                            add(stringResource(R.string.tracking_home_tonight_debt, trackingDuration(tonightNeed.debtPlanExtraMinutes)))
                        }
                        if (tonightNeed.lutealExtraMinutes > 0) {
                            add(stringResource(R.string.tracking_home_tonight_luteal, trackingDuration(tonightNeed.lutealExtraMinutes)))
                        }
                        if (tonightNeed.napCreditMinutes > 0) {
                            add(stringResource(R.string.tracking_home_tonight_nap, trackingDuration(tonightNeed.napCreditMinutes)))
                        }
                        if (tonightNeed.oversleepRiskMinutes > 0) {
                            add(stringResource(R.string.tracking_home_tonight_oversleep, trackingDuration(tonightNeed.oversleepRiskMinutes)))
                        }
                        if (tonightNeed.wasClamped) {
                            add(stringResource(R.string.tracking_home_tonight_clamped))
                        }
                    }
                    Text(
                        text = parts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                // 4.12 F15: caffeine curve at tonight's typical bedtime.
                val caffeineOutlook by habitViewModel.caffeineOutlook.collectAsState()
                caffeineOutlook?.let { outlook ->
                    val belowText = outlook.belowQuarterAtMillis?.let { belowMillis ->
                        val belowTime = remember(belowMillis, locale, use24h) {
                            java.time.format.DateTimeFormatter
                                .ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
                                .format(
                                    java.time.Instant.ofEpochMilli(belowMillis)
                                        .atZone(java.time.ZoneId.systemDefault())
                                )
                        }
                        stringResource(R.string.caffeine_outlook_below, belowTime)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.caffeine_outlook_line,
                            kotlin.math.round(outlook.percentOfPeakAtBedtime).toInt()
                        ) + (belowText?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Breathing room before Last Night: without this the two same-colored cards
        // sit edge to edge and read as one clipped surface.
        Spacer(modifier = Modifier.height(16.dp))

        // Last night's score
        AnimatedVisibility(
            visible = lastSession != null && lastSession!!.isCompleted,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            lastSession?.let { session ->
                val lastNightTitle = remember(session, currentDateKey, locale) {
                    lastNightCardDateTitle(session, currentDateKey, locale)
                } ?: stringResource(R.string.tracking_home_last_night)
                val sessionBadgeRes = when (session.sessionType) {
                    dev.vic41148.somn.core.domain.model.SessionType.SHIFT -> R.string.tracking_home_session_type_shift
                    dev.vic41148.somn.core.domain.model.SessionType.DIARY -> R.string.tracking_home_session_type_diary
                    else -> null
                }
                // F-1/v0.2.8: flat-signal nights have no estimable stages, efficiency, onset, or composite score.
                val metrics = remember(session, lastSessionEpochs, trackingMode, phonePlacement) {
                    sessionDisplayMetrics(
                        session = session,
                        epochs = lastSessionEpochs,
                        mode = trackingMode,
                        placement = phonePlacement
                    )
                }
                val hasDisplayScore = showScores &&
                    session.sessionType.isOvernightScored() &&
                    session.sleepScore > 0 &&
                    !metrics.efficiencyNotEstimated
                SleepCard(
                    title = lastNightTitle,
                    action = sessionBadgeRes?.let { badgeRes ->
                        {
                            androidx.compose.material3.Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = stringResource(badgeRes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                ) {
                    if (hasDisplayScore) {
                        Text(
                            text = scoreTone(session.sleepScore),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = scoreColor(session.sleepScore),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            // F-2 retroactive display, same as Session Detail.
                            val displayMinutes = remember(lastSessionEpochs, session) {
                                if (lastSessionEpochs.isNotEmpty()) {
                                    dev.vic41148.somn.core.domain.usecase.timestampDerivedSleepDurationMinutes(
                                        lastSessionEpochs, session.startTimeMillis, session.endTimeMillis
                                    )
                                } else {
                                    session.sleepDurationMinutes
                                }
                            }
                            val hours = displayMinutes / 60
                            val mins = displayMinutes % 60
                            Text(
                                text = trackingDuration(hours * 60 + mins),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.tracking_home_sleep_duration),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (hasDisplayScore) {
                        SleepScoreRing(
                            score = session.sleepScore,
                            size = 80.dp,
                            strokeWidth = 8.dp
                        )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // #210: sleep debt + bedtime + wake time summary row.
                    val sessionZone = remember(session.timezoneId) {
                        runCatching { java.time.ZoneId.of(session.timezoneId) }
                            .getOrDefault(java.time.ZoneId.systemDefault())
                    }
                    val clockFormatter = remember(use24h, locale, sessionZone) {
                        java.time.format.DateTimeFormatter
                            .ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
                            .withZone(sessionZone)
                    }
                    val debtValue = sleepDebt?.let { debt ->
                        if (debt.totalDebtMinutes > 0) trackingDuration(debt.totalDebtMinutes) else "0m"
                    } ?: "—"
                    val bedTimeText = remember(session.startTimeMillis, clockFormatter) {
                        clockFormatter.format(java.time.Instant.ofEpochMilli(session.startTimeMillis))
                    }
                    val wakeTimeText = remember(session.endTimeMillis, clockFormatter) {
                        clockFormatter.format(java.time.Instant.ofEpochMilli(session.endTimeMillis))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (showHomeSleepDebt) {
                            Column(horizontalAlignment = Alignment.Start) {
                                Text(
                                    text = debtValue,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                                Text(
                                    text = stringResource(R.string.tracking_home_sleep_debt),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Column(horizontalAlignment = if (showHomeSleepDebt) Alignment.CenterHorizontally else Alignment.Start) {
                            Text(
                                text = bedTimeText,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                text = stringResource(R.string.tracking_home_went_to_bed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = wakeTimeText,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                text = stringResource(R.string.tracking_home_woke_up),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    val homeStagesNotEstimated = metrics.stagesNotEstimated

                    if (lastSessionEpochs.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        val stages = remember(lastSessionEpochs, homeStagesNotEstimated) {
                            val source = if (homeStagesNotEstimated) {
                                AdaptiveStageClassifier.asStagesNotEstimated(lastSessionEpochs)
                            } else {
                                lastSessionEpochs
                            }
                            source.map { it.stage }
                        }
                        Hypnogram(
                            stages = stages,
                            height = 104.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToSessionDetail(session.id) },
                            startTimeMillis = session.startTimeMillis,
                            epochTimestampsMillis = remember(lastSessionEpochs) {
                                lastSessionEpochs.map { it.timestampMillis }
                            },
                            sessionEndMillis = session.endTimeMillis,
                            zone = sessionZone,
                            use24h = use24h,
                            showStageLabels = !homeStagesNotEstimated,
                            showCompactLabels = true
                        )
                        if (homeStagesNotEstimated) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.stages_not_estimated_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    PillRow {
                        MetricChip(
                            label = stringResource(R.string.efficiency),
                            value = metrics.efficiencyText,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        MetricChip(
                            label = stringResource(R.string.tracking_home_wakes),
                            value = "${session.wakeEvents}",
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        if (session.sessionType != dev.vic41148.somn.core.domain.model.SessionType.DIARY) {
                            MetricChip(
                                label = stringResource(R.string.tracking_home_sounds),
                                value = "$lastSessionAudioCount",
                                onClick = { onNavigateToSessionDetail(session.id) },
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                    }

                    // Score explanation, hidden with the kill-switch (score-derived copy).
                    if (hasDisplayScore) {
                    lastScore?.let { score ->
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = score.explanationFor(locale),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(
                        onClick = { onNavigateToSessionDetail(session.id) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = stringResource(R.string.tracking_home_night_details))
                    }
                }
            }
        }

        // Empty state
        if (lastSession == null) {
            Spacer(modifier = Modifier.height(24.dp))
            SleepCard {
                Text(
                    text = stringResource(R.string.tracking_home_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Diary mode (4.8): tapped block + morning form, no sensors. Shown only
        // while sensor tracking is idle so a night is never logged twice. Stay visible
        // while an entry is open or waiting for save even if the card toggle is off.
        if (trackingState == TrackingState.IDLE && (showHomeDiary || diaryStart != null || diaryPendingStop != null)) {
            Spacer(modifier = Modifier.height(16.dp))
            SleepCard(title = stringResource(R.string.diary_title)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    when {
                        diaryPendingStop != null -> DiaryMorningForm(
                            startMillis = diaryStart ?: diaryPendingStop!!,
                            stopMillis = diaryPendingStop!!,
                            use24h = use24h,
                            isSaving = isSavingDiary,
                            onSave = { latency, awakenings, waso, quality, notes, start, stop, onResult ->
                                viewModel.saveDiaryEntry(
                                    latencyMinutes = latency,
                                    awakenings = awakenings,
                                    wasoMinutes = waso,
                                    subjectiveQuality = quality,
                                    notes = notes,
                                    startMillisOverride = start,
                                    stopMillisOverride = stop,
                                    onResult = onResult
                                )
                            },
                            onCancel = { viewModel.cancelDiaryEntry() }
                        )
                        diaryStart != null -> {
                            val startText = remember(diaryStart, locale, use24h) {
                                java.time.format.DateTimeFormatter
                                    .ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
                                    .format(
                                        java.time.Instant.ofEpochMilli(diaryStart!!)
                                            .atZone(java.time.ZoneId.systemDefault())
                                    )
                            }
                            Text(
                                text = stringResource(R.string.diary_in_progress, startText),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(onClick = { viewModel.stopDiaryEntry() }) {
                                Text(stringResource(R.string.diary_stop))
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            // Abandoning an open block must not require tapping Stop
                            // first. Blocks open longer than 5 minutes confirm before
                            // the recorded start is thrown away.
                            var showOpenDiscardConfirm by remember(diaryStart) { mutableStateOf(false) }
                            val openDiscardNeedsConfirm =
                                System.currentTimeMillis() - diaryStart!! > 5 * 60_000L
                            OutlinedButton(onClick = {
                                if (openDiscardNeedsConfirm) {
                                    showOpenDiscardConfirm = true
                                } else {
                                    viewModel.cancelDiaryEntry()
                                }
                            }) {
                                Text(stringResource(R.string.diary_cancel))
                            }
                            if (showOpenDiscardConfirm) {
                                DiaryDiscardDialog(
                                    onDismiss = { showOpenDiscardConfirm = false },
                                    onConfirm = {
                                        showOpenDiscardConfirm = false
                                        viewModel.cancelDiaryEntry()
                                    }
                                )
                            }
                        }
                        else -> {
                            Text(
                                text = stringResource(R.string.diary_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(onClick = { viewModel.startDiaryEntry() }) {
                                Text(stringResource(R.string.diary_start))
                            }
                        }
                    }
                }
            }
        }

        // This week, per-stat rings so each stat's current state reads at a glance.
        weekSummary.takeIf { showHomeThisWeek }?.let { summary ->
            Spacer(modifier = Modifier.height(16.dp))
            SleepCard(title = stringResource(R.string.tracking_home_this_week)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    if (showScores) {
                    StatRing(
                        label = stringResource(R.string.tracking_home_score),
                        value = if (summary.hasScoredSessions) "${summary.avgScore}" else "—",
                        fraction = if (summary.hasScoredSessions) summary.avgScore / 100f else 0f,
                        color = if (summary.hasScoredSessions) {
                            scoreColor(summary.avgScore)
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                        size = 72.dp,
                        strokeWidth = 8.dp,
                        onClick = onNavigateToTrends
                    )
                    }
                    StatRing(
                        label = stringResource(R.string.tracking_home_sleep),
                        value = trackingDuration(summary.avgDurationMinutes),
                        fraction = (summary.avgDurationMinutes / targetSleepMinutes.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        color = MaterialTheme.colorScheme.primary,
                        size = 72.dp,
                        strokeWidth = 8.dp,
                        onClick = onNavigateToTrends
                    )
                    StatRing(
                        label = stringResource(R.string.efficiency),
                        value = if (summary.hasEstimatedEfficiency) "${summary.avgEfficiencyPercent}%" else "—",
                        fraction = if (summary.hasEstimatedEfficiency) summary.avgEfficiencyPercent / 100f else 0f,
                        color = MaterialTheme.colorScheme.tertiary,
                        size = 72.dp,
                        strokeWidth = 8.dp,
                        onClick = onNavigateToTrends
                    )
                }
            }
        }

        // Spec §5 Weekly Rhythm card: 7 tappable day bars plus the x/7 ring,
        // the widget-level expression of the Consistency Streak (showing up only).
        // A night is filed under the day you woke up (issue #143), primary nights
        // (MAIN_SLEEP, DIARY, SHIFT) only, the longest one when a day holds several.
        // See SleepDay.kt for the rule.
        val rhythmDays = remember(recentSessions, currentDateKey, restModeSince) {
            weeklyRhythm(recentSessions, excludeSinceMillis = restModeSince)
        }
        if (showHomeWeeklyRhythm && rhythmDays.any { it.second != null }) {
            Spacer(modifier = Modifier.height(16.dp))
            WeeklyRhythmCard(
                days = rhythmDays,
                showScores = showScores,
                locale = locale,
                targetSleepMinutes = targetSleepMinutes,
                onDayClick = onNavigateToMorningReview,
                onRingClick = onNavigateToTrends
            )
        }

        // Sleep Debt card, the single most-actionable recovery tip on its face
        // (spec §5: one tip, not all four at once).
        val recoveryTip = recoveryPlan?.additionalMinutesPerNight?.takeIf { it > 0 }?.let {
            stringResource(R.string.tracking_home_recovery, trackingDuration(it))
        }
        if (showHomeSleepDebt) {
            sleepDebt?.let { debt ->
                Spacer(modifier = Modifier.height(16.dp))
                SleepDebtHomeCard(debt = debt, tip = recoveryTip, onClick = onNavigateToDebt)
            }
        }

        // Spec §5 Wind-down CTA, evenings only (17:00–23:00). One tap into the toolkit.
        // Keyed on date + hour (both tick above): a keyless remember froze the gate at
        // first composition, so the card never appeared at 17:00 nor hid at midnight
        // while Home stayed composed.
        val eveningNow = remember(currentDateKey, currentHour) {
            currentHour in 17..23
        }
        if (showHomeWindDown && eveningNow) {
            Spacer(modifier = Modifier.height(16.dp))
            SleepCard(title = stringResource(R.string.tracking_home_wind_down_title)) {
                Text(
                    text = stringResource(R.string.tracking_home_wind_down),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onNavigateToWindDown,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.Spa,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.tracking_home_open_wind_down))
                }
            }
        }

        // Spec §5 Smart Alarm card: next enabled alarm plus its smart window.
        val nextAlarmToday = remember(alarms, locale, currentDateKey) {
            val nowMillis = System.currentTimeMillis()
            // Next firing honors repeatDays via Alarm.nextTriggerMillis (shared with the
            // scheduler and smart-wake watching); the card only adds Today/Tomorrow.
            val next = alarms.filter { it.isEnabled }
                .minByOrNull { it.nextTriggerMillis(nowMillis) }
            next?.let { alarm ->
                val triggerMillis = alarm.nextTriggerMillis(nowMillis)
                val trigger = java.util.Calendar.getInstance()
                    .apply { timeInMillis = triggerMillis }
                val today = java.util.Calendar.getInstance()
                    .apply { timeInMillis = nowMillis }
                fun sameDay(other: java.util.Calendar) =
                    trigger.get(java.util.Calendar.YEAR) == other.get(java.util.Calendar.YEAR) &&
                        trigger.get(java.util.Calendar.DAY_OF_YEAR) ==
                        other.get(java.util.Calendar.DAY_OF_YEAR)
                val tomorrow = java.util.Calendar.getInstance()
                    .apply { timeInMillis = nowMillis; add(java.util.Calendar.DAY_OF_YEAR, 1) }
                val dayLabelRes = when {
                    sameDay(today) -> R.string.tracking_home_today
                    sameDay(tomorrow) -> R.string.tracking_home_tomorrow
                    else -> null
                }
                val formattedDay = if (dayLabelRes == null) {
                    java.text.SimpleDateFormat("EEEE", locale).format(java.util.Date(triggerMillis))
                } else {
                    ""
                }
                Triple(alarm, dayLabelRes, formattedDay)
            }
        }
        if (showHomeSmartAlarm) {
            Spacer(modifier = Modifier.height(16.dp))
            if (nextAlarmToday != null) {
                val (alarm, dayLabelRes, formattedDay) = nextAlarmToday
                val dayLabel = if (dayLabelRes != null) stringResource(dayLabelRes) else formattedDay
                val alarmTime = formatClock(alarm.hour, alarm.minute, locale, use24h)
                SleepCard(
                    title = stringResource(R.string.tracking_home_smart_alarm),
                    modifier = Modifier.clickable { onNavigateToAlarms() }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "$dayLabel · $alarmTime",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            val windowStart =
                                (alarm.hour * 60 + alarm.minute - alarm.wakeWindowMinutes + 1440) % 1440
                            Text(
                                text = stringResource(
                                    R.string.tracking_home_alarm_window,
                                    formatClock(windowStart / 60, windowStart % 60, locale, use24h),
                                    alarmTime
                                ) +
                                    if (alarm.label.isNotBlank()) " · ${alarm.label}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.Alarm,
                            contentDescription = stringResource(R.string.tracking_home_next_alarm_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }
            } else {
                SleepCard(title = stringResource(R.string.tracking_home_smart_alarm)) {
                    Text(
                        text = stringResource(R.string.tracking_home_alarm_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onNavigateToAlarms,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.tracking_home_set_alarm)) }
                }
            }
        }

        // The floating dock overlays content (no Scaffold slot), trailing
        // clearance so the last card scrolls clear of the pill (#214).
        Spacer(modifier = Modifier.height(96.dp))
    }
}

/**
 * Returns a formatted calendar date (e.g. "Mon, Dec 28") when [session] woke up
 * before yesterday relative to [today]; returns null when it is from today or
 * yesterday so Home shows the localized "Last Night" label.
 */
internal fun lastNightCardDateTitle(
    session: SleepSession,
    today: java.time.LocalDate,
    locale: java.util.Locale
): String? {
    val zone = runCatching { java.time.ZoneId.of(session.timezoneId) }
        .getOrDefault(java.time.ZoneId.systemDefault())
    val refMillis = if (session.endTimeMillis > 0L) session.endTimeMillis else session.startTimeMillis
    val wakeDate = java.time.Instant.ofEpochMilli(refMillis).atZone(zone).toLocalDate()
    if (!wakeDate.isBefore(today.minusDays(1))) return null
    return java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(wakeDate)
}

/** Spec §4.1/§6: neutral-to-warm band words, never "poor" or "bad". */
@Composable
private fun scoreTone(score: Int): String = when {
    score >= 80 -> stringResource(R.string.tracking_home_tone_great)
    score >= 60 -> stringResource(R.string.tracking_home_tone_solid)
    score >= 40 -> stringResource(R.string.tracking_home_tone_steady)
    else -> stringResource(R.string.tracking_home_tone_recovering)
}

/**
 * Spec §5 Weekly Rhythm card: one bar per night (height = duration, color = stage
 * mix via the score tier), the x/7 consistency ring beside them. Bars with a session
 * jump straight to that Morning Review.
 */
/** Shared discard confirmation for an open or pending diary block. */
@Composable
private fun DiaryDiscardDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.diary_discard_title)) },
        text = { Text(stringResource(R.string.diary_discard_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    stringResource(R.string.diary_cancel),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.diary_discard_keep))
            }
        }
    )
}

/** Time-of-day picker over the date the tapped/adjusted value already carries. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiaryTimePickerDialog(
    initialMillis: Long,
    is24Hour: Boolean,
    titleRes: Int,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    val zone = java.time.ZoneId.systemDefault()
    val initial = java.time.Instant.ofEpochMilli(initialMillis).atZone(zone)
    val pickerState = androidx.compose.material3.rememberTimePickerState(
        initialHour = initial.hour,
        initialMinute = initial.minute,
        is24Hour = is24Hour
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = { androidx.compose.material3.TimePicker(state = pickerState) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(
                    initial.toLocalDate().atTime(pickerState.hour, pickerState.minute)
                        .atZone(zone).toInstant().toEpochMilli()
                )
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.diary_discard_keep)) }
        }
    )
}

/**
 * 4.8 morning form: recorded start/stop (adjustable), latency, awakenings, WASO,
 * subjective quality, and notes for a stopped diary block. Every input clears a
 * shown validation error immediately; the typed error VM-side names the problem.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiaryMorningForm(
    startMillis: Long,
    stopMillis: Long,
    use24h: Boolean,
    isSaving: Boolean = false,
    onSave: (
        latencyMinutes: Int,
        awakenings: Int,
        wasoMinutes: Int,
        quality: Int,
        notes: String,
        startMillis: Long,
        stopMillis: Long,
        onResult: (dev.vic41148.somn.core.domain.usecase.DiaryValidationError?) -> Unit
    ) -> Unit,
    onCancel: () -> Unit
) {
    var latency by rememberSaveable { mutableStateOf(15f) }
    var awakenings by rememberSaveable { mutableStateOf(1) }
    var waso by rememberSaveable { mutableStateOf(10f) }
    var quality by rememberSaveable { mutableStateOf(3) }
    var notes by rememberSaveable { mutableStateOf("") }
    var adjustedStart by rememberSaveable(startMillis) {
        androidx.compose.runtime.mutableLongStateOf(startMillis)
    }
    var adjustedStop by rememberSaveable(stopMillis) {
        androidx.compose.runtime.mutableLongStateOf(stopMillis)
    }
    var errorName by rememberSaveable { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showStartPicker by remember { mutableStateOf(false) }
    var showStopPicker by remember { mutableStateOf(false) }
    val formLocale = LocalConfiguration.current.locales[0]
    fun formatDiaryTime(millis: Long): String =
        java.time.format.DateTimeFormatter
            .ofPattern(if (use24h) "d MMM HH:mm" else "d MMM h:mm a", formLocale)
            .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))
    val moodLabels = listOf(
        stringResource(R.string.mood_exhausted),
        stringResource(R.string.mood_tired),
        stringResource(R.string.mood_okay),
        stringResource(R.string.mood_good),
        stringResource(R.string.mood_great)
    )

    Column {
        Text(
            text = stringResource(R.string.diary_form_title),
            style = MaterialTheme.typography.titleSmall
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.diary_start_time, formatDiaryTime(adjustedStart)),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = stringResource(R.string.diary_stop_time, formatDiaryTime(adjustedStop)),
            style = MaterialTheme.typography.bodyMedium
        )
        val previewTimeInBedMinutes =
            ((adjustedStop - adjustedStart) / 60_000L).toInt().coerceAtLeast(0)
        Text(
            text = stringResource(
                R.string.diary_time_in_bed_preview,
                dev.vic41148.somn.core.domain.usecase.formatDurationShort(previewTimeInBedMinutes)
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showStartPicker = true }) {
                Text(stringResource(R.string.diary_adjust_start))
            }
            OutlinedButton(onClick = { showStopPicker = true }) {
                Text(stringResource(R.string.diary_adjust_stop))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.diary_latency, latency.toInt()),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = latency,
            onValueChange = {
                latency = it
                errorName = null
            },
            valueRange = 0f..120f,
            steps = 23
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.diary_awakenings, awakenings),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = {
                awakenings = (awakenings - 1).coerceAtLeast(0)
                errorName = null
            }) {
                Text(stringResource(R.string.diary_minus))
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(onClick = {
                awakenings = (awakenings + 1).coerceAtMost(30)
                errorName = null
            }) {
                Text(stringResource(R.string.diary_plus))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.diary_waso, waso.toInt()),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = waso,
            onValueChange = {
                waso = it
                errorName = null
            },
            valueRange = 0f..180f,
            steps = 35
        )
        Text(
            text = stringResource(R.string.diary_quality),
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(modifier = Modifier.height(4.dp))
        // FlowRow: five intrinsic-width chips overflow a plain Row on narrow
        // screens (the "Great" chip was clipped off the edge and untappable).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            moodLabels.forEachIndexed { index, label ->
                FilterChip(
                    selected = quality == index + 1,
                    onClick = {
                        quality = index + 1
                        errorName = null
                    },
                    label = {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = notes,
            onValueChange = {
                notes = it
                errorName = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.diary_notes_label)) },
            singleLine = true
        )
        val diaryError = errorName?.let { name ->
            runCatching { dev.vic41148.somn.core.domain.usecase.DiaryValidationError.valueOf(name) }
                .getOrNull()
        }
        if (diaryError != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(
                    when (diaryError) {
                        dev.vic41148.somn.core.domain.usecase.DiaryValidationError.TOO_SHORT ->
                            R.string.diary_error_too_short
                        dev.vic41148.somn.core.domain.usecase.DiaryValidationError.TOO_LONG ->
                            R.string.diary_error_too_long
                        dev.vic41148.somn.core.domain.usecase.DiaryValidationError.STOP_BEFORE_START ->
                            R.string.diary_error_stop_before_start
                        dev.vic41148.somn.core.domain.usecase.DiaryValidationError.LATENCY_WASO_EXCEEDS_BLOCK ->
                            R.string.diary_error_latency_waso
                        dev.vic41148.somn.core.domain.usecase.DiaryValidationError.INVALID_QUALITY ->
                            R.string.diary_error_invalid_quality
                        dev.vic41148.somn.core.domain.usecase.DiaryValidationError.ALREADY_SAVING ->
                            R.string.diary_error_already_saving
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showDiscardConfirm = true }) {
                Text(stringResource(R.string.diary_cancel))
            }
            Button(
                enabled = !isSaving,
                onClick = {
                    onSave(
                        latency.toInt(), awakenings, waso.toInt(), quality, notes,
                        adjustedStart, adjustedStop
                    ) { error ->
                        errorName = error?.name
                    }
                }
            ) {
                Text(stringResource(R.string.diary_save))
            }
        }
        if (showDiscardConfirm) {
            DiaryDiscardDialog(
                onDismiss = { showDiscardConfirm = false },
                onConfirm = {
                    showDiscardConfirm = false
                    onCancel()
                }
            )
        }
        if (showStartPicker) {
            DiaryTimePickerDialog(
                initialMillis = adjustedStart,
                is24Hour = use24h,
                titleRes = R.string.diary_adjust_start,
                onDismiss = { showStartPicker = false },
                onConfirm = { picked ->
                    adjustedStart = picked
                    errorName = null
                    showStartPicker = false
                }
            )
        }
        if (showStopPicker) {
            DiaryTimePickerDialog(
                initialMillis = adjustedStop,
                is24Hour = use24h,
                titleRes = R.string.diary_adjust_stop,
                onDismiss = { showStopPicker = false },
                onConfirm = { picked ->
                    adjustedStop = picked
                    errorName = null
                    showStopPicker = false
                }
            )
        }
    }
}

/** Label-only night word (EN 1/few-other, RU 1/few/other) for the x/7 ring caption. */
@Composable
private fun nightsRingLabel(count: Int): String {
    val isRu = LocalConfiguration.current.locales[0]?.language == "ru"
    val res = if (!isRu) {
        if (count == 1) R.string.tracking_home_night_label_one
        else R.string.tracking_home_night_label_other
    } else {
        when {
            count % 10 == 1 && count % 100 != 11 -> R.string.tracking_home_night_label_one
            count % 10 in 2..4 && count % 100 !in 12..14 -> R.string.tracking_home_night_label_few
            else -> R.string.tracking_home_night_label_other
        }
    }
    return stringResource(res)
}

/** Baseline-pending line with the night count pluralised for the current locale. */
@Composable
private fun baselinePendingLabel(count: Int): String {
    val isRu = LocalConfiguration.current.locales[0]?.language == "ru"
    val res = if (!isRu) {
        if (count == 1) R.string.tracking_home_baseline_pending_one
        else R.string.tracking_home_baseline_pending_other
    } else {
        when {
            count % 10 == 1 && count % 100 != 11 -> R.string.tracking_home_baseline_pending_one
            count % 10 in 2..4 && count % 100 !in 12..14 -> R.string.tracking_home_baseline_pending_few
            else -> R.string.tracking_home_baseline_pending_other
        }
    }
    return stringResource(res, count)
}

/**
 * True when a rhythm bar may wear the sensor score color. Diary nights carry a
 * synthetic self-reported sub-score and unscored rows carry 0, so both stay in the
 * neutral primary color instead of impersonating a measured score.
 */
internal fun rhythmBarUsesScoreColor(session: SleepSession, showScores: Boolean): Boolean =
    showScores &&
        session.sessionType != dev.vic41148.somn.core.domain.model.SessionType.DIARY &&
        session.sessionType.isOvernightScored() &&
        session.sleepScore > 0

@Composable
private fun WeeklyRhythmCard(
    days: List<Pair<java.time.LocalDate, SleepSession?>>,
    showScores: Boolean,
    locale: java.util.Locale,
    targetSleepMinutes: Int = 480,
    onDayClick: (Long) -> Unit,
    onRingClick: () -> Unit
) {
    val logged = days.count { it.second != null }
    SleepCard(title = stringResource(R.string.tracking_home_weekly_rhythm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatRing(
                label = nightsRingLabel(logged),
                value = "$logged/7",
                fraction = (logged / 7f).coerceIn(0f, 1f),
                color = MaterialTheme.colorScheme.primary,
                size = 64.dp,
                strokeWidth = 8.dp,
                onClick = onRingClick
            )
            Spacer(modifier = Modifier.width(12.dp))
            Row(
                modifier = Modifier
                    .weight(1f)
                    .wrapContentHeight(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Bottom
            ) {
                days.forEach { (day, session) ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = session != null) {
                                session?.let { onDayClick(it.id) }
                            }
                            .padding(vertical = 4.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.BottomCenter,
                            modifier = Modifier.height(72.dp)
                        ) {
                            val fraction = session
                                ?.let { (it.cappedDurationMinutes() / targetSleepMinutes.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) }
                                ?: 0f
                            Box(
                                modifier = Modifier
                                    .width(12.dp)
                                    .height(
                                        if (session == null) 4.dp
                                        else (16 + 56 * fraction).dp
                                    )
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        when {
                                            session == null ->
                                                MaterialTheme.colorScheme.surfaceVariant
                                            rhythmBarUsesScoreColor(session, showScores) ->
                                                scoreColor(session.sleepScore)
                                            else -> MaterialTheme.colorScheme.primary
                                        }
                                    )
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = day.dayOfWeek.getDisplayName(
                                java.time.format.TextStyle.NARROW,
                                locale
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (day == days.last().first) FontWeight.SemiBold
                            else FontWeight.Normal,
                            color = if (session != null) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MorningReadyCard(
    readiness: ReadinessResult?,
    hasAnySessions: Boolean,
    restMode: Boolean,
    isMorning: Boolean = true,
    showScores: Boolean = true,
    onRingClick: () -> Unit
) {
    val cardTitle = stringResource(
        if (isMorning) R.string.tracking_home_morning_ready
        else R.string.tracking_home_todays_readiness
    )
    Spacer(modifier = Modifier.height(16.dp))
    if (readiness == null) {
        if (!hasAnySessions) return
        SleepCard(title = cardTitle) {
            Text(
                text = stringResource(R.string.tracking_home_verdict_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }
        return
    }

    var expanded by remember { mutableStateOf(false) }
    val verdict = when (readiness.zone) {
        dev.vic41148.somn.core.domain.usecase.ReadinessZone.READY ->
            stringResource(R.string.tracking_home_verdict_ready)
        dev.vic41148.somn.core.domain.usecase.ReadinessZone.STEADY ->
            stringResource(R.string.tracking_home_verdict_steady)
        dev.vic41148.somn.core.domain.usecase.ReadinessZone.REST ->
            stringResource(R.string.tracking_home_verdict_rest)
    }
    SleepCard(title = cardTitle) {
        if (restMode) {
            Text(
                text = stringResource(R.string.tracking_home_rest_mode),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Spec §6.6: the verdict ring and its number hide with the kill-switch,
            // the words stay (guidance, not a score).
            if (showScores) {
            StatRing(
                label = stringResource(readinessZoneLabelRes(readiness.zone)),
                value = "${readiness.score}",
                fraction = readiness.score / 100f,
                color = readinessColor(readiness.zone),
                showLabel = false,
                onClick = onRingClick
            )
            Spacer(modifier = Modifier.width(16.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(readinessZoneLabelRes(readiness.zone)),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (showScores) readinessColor(readiness.zone)
                    else MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = verdict,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                if (!readiness.isCalibrated) {
                    LinearProgressIndicator(
                        progress = { readiness.nightsUsed / 3f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = baselinePendingLabel(readiness.nightsUsed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(R.string.tracking_home_baseline_done, readiness.nightsUsed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        AnimatedVisibility(visible = expanded, enter = fadeIn(), exit = fadeOut()) {
            val activeWeight = readiness.contributors.filter { it.hasData }
                .sumOf { it.weight.toDouble() }.toFloat()
            Column(modifier = Modifier.padding(top = 12.dp)) {
                readiness.contributors.forEach { c ->
                    val labelText = if (c.hasData && activeWeight > 0f) {
                        val pct = kotlin.math.round(c.weight / activeWeight * 100f).toInt()
                        stringResource(R.string.tracking_home_contributor_weight, c.label, pct)
                    } else {
                        c.label
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = labelText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = c.detail.ifBlank { stringResource(R.string.tracking_home_not_enough_data) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = if (c.hasData && showScores) "${c.score}" else "–",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (c.hasData && showScores) scoreColor(c.score)
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                readiness.capReason?.let { reason ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(
                            when (reason) {
                                dev.vic41148.somn.core.domain.usecase.ReadinessCapReason.VERY_SHORT_SLEEP ->
                                    R.string.tracking_home_readiness_cap_very_short
                                dev.vic41148.somn.core.domain.usecase.ReadinessCapReason.SHORT_SLEEP ->
                                    R.string.tracking_home_readiness_cap_short
                                dev.vic41148.somn.core.domain.usecase.ReadinessCapReason.LOW_SLEEP_SCORE ->
                                    R.string.tracking_home_readiness_cap_low_score
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(
                    stringResource(
                        if (expanded) R.string.tracking_home_hide_details
                        else R.string.tracking_home_why_verdict
                    )
                )
            }
        }
    }
}

@Composable
private fun SleepDebtHomeCard(debt: SleepDebt, tip: String?, onClick: () -> Unit) {
    val hasAnyData = debt.dailyBreakdown.any { it.hasData }
    val levelColor = when {
        !hasAnyData -> MaterialTheme.colorScheme.onSurfaceVariant
        debt.level == DebtLevel.NONE -> MaterialTheme.colorScheme.primary
        debt.level == DebtLevel.MILD -> DebtMild
        debt.level == DebtLevel.MODERATE -> DebtModerate
        else -> MaterialTheme.colorScheme.error
    }

    val h = debt.totalDebtMinutes / 60
    val m = debt.totalDebtMinutes % 60
    val debtStr = when {
        !hasAnyData -> stringResource(R.string.tracking_home_debt_no_data)
        debt.totalDebtMinutes == 0 -> debtLevelLabel(DebtLevel.NONE)
        else -> trackingDuration(h * 60 + m)
    }

    SleepCard(modifier = Modifier.clickable { onClick() }) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.tracking_home_sleep_debt),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = buildString {
                        append(debtStr)
                        if (hasAnyData) {
                            append("  •  ")
                            append(debt.trend.glyph).append(' ').append(stringResource(debtTrendLabelRes(debt.trend)))
                            if (debt.level != DebtLevel.NONE) {
                                append("  •  ").append(
                                    debtLevelLabel(debt.level).replaceFirstChar {
                                        if (it.isUpperCase()) it.lowercaseChar() else it
                                    }
                                )
                            }
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = levelColor
                )
                Text(
                    text = tip ?: stringResource(R.string.tracking_home_debt_more),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                imageVector = debtTrendIcon(debt.trend),
                contentDescription = stringResource(R.string.tracking_home_debt_more),
                tint = levelColor,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun trackingDuration(minutes: Int): String =
    if (minutes >= 60) stringResource(R.string.tracking_home_duration_hr, minutes / 60, minutes % 60)
    else stringResource(R.string.tracking_home_duration_min, minutes)

// Debt severity reads as a short noun phrase under the trend arrow ("Стабильно · Нет
// дефицита") instead of the bare enum label, which used to render as "Стабилен · Нет".
@Composable
private fun debtLevelLabel(level: DebtLevel): String = stringResource(
    when (level) {
        DebtLevel.NONE -> R.string.tracking_home_debt_none
        DebtLevel.MILD -> R.string.tracking_home_debt_mild
        DebtLevel.MODERATE -> R.string.tracking_home_debt_moderate
        DebtLevel.SEVERE -> R.string.tracking_home_debt_severe
    }
)

internal fun homeGreetingRes(hour: Int): Int = when (hour) {
    in 5..11 -> R.string.tracking_home_greeting_morning
    in 12..16 -> R.string.tracking_home_greeting_afternoon
    in 17..20 -> R.string.tracking_home_greeting_evening
    else -> R.string.tracking_home_subtitle
}

internal fun debtTrendIcon(trend: dev.vic41148.somn.core.domain.model.DebtTrend): ImageVector = when (trend) {
    dev.vic41148.somn.core.domain.model.DebtTrend.IMPROVING -> Icons.AutoMirrored.Filled.TrendingUp
    dev.vic41148.somn.core.domain.model.DebtTrend.STABLE -> Icons.AutoMirrored.Filled.TrendingFlat
    dev.vic41148.somn.core.domain.model.DebtTrend.WORSENING -> Icons.AutoMirrored.Filled.TrendingDown
    dev.vic41148.somn.core.domain.model.DebtTrend.INSUFFICIENT_DATA -> Icons.AutoMirrored.Filled.KeyboardArrowRight
}

private fun debtTrendLabelRes(trend: dev.vic41148.somn.core.domain.model.DebtTrend): Int = when (trend) {
    dev.vic41148.somn.core.domain.model.DebtTrend.IMPROVING -> R.string.tracking_home_trend_improving
    dev.vic41148.somn.core.domain.model.DebtTrend.STABLE -> R.string.tracking_home_trend_stable
    dev.vic41148.somn.core.domain.model.DebtTrend.WORSENING -> R.string.tracking_home_trend_worsening
    dev.vic41148.somn.core.domain.model.DebtTrend.INSUFFICIENT_DATA -> R.string.tracking_home_trend_insufficient
}

private fun sessionTypeLabelRes(type: dev.vic41148.somn.core.domain.model.SessionType): Int = when (type) {
    dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP -> R.string.tracking_home_session_type_main
    dev.vic41148.somn.core.domain.model.SessionType.NAP -> R.string.tracking_home_session_type_nap
    dev.vic41148.somn.core.domain.model.SessionType.COMMUTE -> R.string.tracking_home_session_type_commute
    dev.vic41148.somn.core.domain.model.SessionType.SHIFT -> R.string.tracking_home_session_type_shift
    dev.vic41148.somn.core.domain.model.SessionType.DIARY -> R.string.tracking_home_session_type_diary
}

private fun readinessZoneLabelRes(zone: dev.vic41148.somn.core.domain.usecase.ReadinessZone): Int = when (zone) {
    dev.vic41148.somn.core.domain.usecase.ReadinessZone.READY -> R.string.tracking_home_readiness_ready
    dev.vic41148.somn.core.domain.usecase.ReadinessZone.STEADY -> R.string.tracking_home_readiness_steady
    dev.vic41148.somn.core.domain.usecase.ReadinessZone.REST -> R.string.tracking_home_readiness_rest
}
