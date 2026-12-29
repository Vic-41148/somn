package dev.vic41148.somn.app.navigation

import android.content.Intent
import dev.vic41148.somn.app.R
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessAlarm
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Nightlight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.vic41148.somn.app.integration.UpdateIntegration
import dev.vic41148.somn.core.notifications.NotificationEngine
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import dev.vic41148.somn.feature.alarm.service.AlarmService
import dev.vic41148.somn.feature.alarm.ui.AlarmEditScreen
import dev.vic41148.somn.feature.alarm.ui.AlarmFiringScreen
import dev.vic41148.somn.feature.alarm.ui.AlarmHistoryScreen
import dev.vic41148.somn.feature.alarm.ui.AlarmListScreen
import dev.vic41148.somn.feature.analytics.ui.CircadianInsightsScreen
import dev.vic41148.somn.feature.analytics.ui.HistoryScreen
import dev.vic41148.somn.feature.analytics.ui.ManualSessionScreen
import dev.vic41148.somn.feature.analytics.ui.ReportsScreen
import dev.vic41148.somn.feature.analytics.ui.SessionDetailScreen
import dev.vic41148.somn.feature.analytics.ui.TrendsScreen
import dev.vic41148.somn.feature.analytics.ui.VitalsScreen
import dev.vic41148.somn.feature.habits.ui.CorrelationInsightsScreen
import dev.vic41148.somn.feature.habits.ui.DailyLogScreen
import dev.vic41148.somn.feature.habits.ui.MedicationLogScreen
import dev.vic41148.somn.feature.habits.ui.SleepDebtDetailScreen
import dev.vic41148.somn.feature.onboarding.ui.OnboardingFlow
import dev.vic41148.somn.app.settings.LicensesScreen
import dev.vic41148.somn.feature.settings.ui.DataExportBackupScreen
import dev.vic41148.somn.feature.settings.ui.MenopauseSurveyScreen
import dev.vic41148.somn.feature.settings.ui.SettingsScreen
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import dev.vic41148.somn.feature.tracking.ui.HomeScreen
import dev.vic41148.somn.feature.tracking.ui.MorningReviewScreen
import dev.vic41148.somn.feature.tracking.ui.SensorTestScreen
import dev.vic41148.somn.feature.tracking.ui.TrackingScreen
import dev.vic41148.somn.feature.winddown.ui.ADHDCooldownScreen
import dev.vic41148.somn.feature.winddown.ui.BreathingExerciseScreen
import dev.vic41148.somn.feature.winddown.ui.CognitiveWindDownScreen
import dev.vic41148.somn.feature.winddown.ui.WindDownToolkitScreen

sealed class Screen(val route: String, val label: Int, val icon: ImageVector) {
    data object Home : Screen("home", R.string.nav_home, Icons.Default.Nightlight)
    data object Habits : Screen("habits", R.string.nav_habits, Icons.Default.Spa)
    data object History : Screen("history", R.string.nav_history, Icons.Default.BarChart)
    data object Alarms : Screen("alarms", R.string.nav_alarms, Icons.Default.AccessAlarm)
    data object Settings : Screen("settings", R.string.nav_settings, Icons.Default.Settings)
}

private val bottomNavScreens = listOf(
    Screen.Home,
    Screen.Habits,
    Screen.History,
    Screen.Alarms,
    Screen.Settings
)

private val bottomNavRoutes = bottomNavScreens.map { it.route }.toSet()

/**
 * Switches to a top-level tab and pops it back to its root. Restoring a tab's last inner
 * page made Home look dead after visiting a detail route. Shared by the dock taps and
 * Home's "Set an alarm" card so both switch tabs instead of stacking Alarms over Home.
 */
private fun NavHostController.navigateToTab(screen: Screen) {
    // Already on this tab: do not re-navigate. popUpTo(start) would pop the
    // current tab and push a fresh copy, resetting scroll and screen state.
    if (currentDestination?.route == screen.route) return
    navigate(screen.route) {
        popUpTo(graph.findStartDestination().id)
        launchSingleTop = true
    }
}

/** Routes where the bottom bar should be hidden. */
private val hideNavRoutes = setOf(
    "onboarding",
    "tracking",
    "morning_review/{sessionId}",
    "session_detail/{sessionId}",
    "alarm_firing",
    "alarm_edit/{alarmId}",
    "medication_log",
    "sleep_debt",
    "correlation_insights",
    "circadian_insights",
    "trends",
    "vitals",
    "reports",
    "meno_survey",
    "manual_session",
    "breathing_exercise",
    "cognitive_winddown",
    "adhd_cooldown",
    "wind_down",
    "alarm_history",
    "data_export",
    "licenses",
    "sensor_test",
    "updates"
)

@Composable
fun SleepNavGraph(
    isOnboardingCompleted: Boolean,
    updateIntegrations: Set<@JvmSuppressWildcards UpdateIntegration>,
    dockBubbleOnPress: Boolean = true,
    launchIntent: Intent? = null
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val startDestination = if (isOnboardingCompleted) Screen.Home.route else "onboarding"

    val hideBottomBar = currentDestination?.route in hideNavRoutes

    // AnimatedVisibility only animates a false->true flip, so start hidden and
    // flip on first composition: cold starts get the slide-in too, not just
    // returns from bar-hiding routes.
    var bottomBarEntered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { bottomBarEntered = true }

    // The alarm_firing route used to be registered but unreachable, nothing ever navigated to
    // it, so while the alarm was ringing the in-app full-screen experience only ever existed as
    // the system AlarmActivity. If the full-screen intent is unavailable (API 34+ can revoke the
    // permission) that left no in-app firing surface. Navigate here whenever a firing episode
    // starts while the app is open, and leave when the episode ends (dismiss, or snooze, which
    // the service now reports as ending the episode). During the WAKE-01 confirmation window the
    // route is kept so the screen can show its countdown.
    val isAlarmFiring by AlarmService.isAlarmFiring.collectAsState()
    val alarmPhase by AlarmService.phase.collectAsState()
    val currentRoute = currentDestination?.route

    LaunchedEffect(isAlarmFiring, alarmPhase, currentRoute) {
        when {
            isAlarmFiring && currentRoute != "alarm_firing" ->
                navController.navigate("alarm_firing")

            alarmPhase == AlarmService.AlarmPhase.DISMISSED && currentRoute == "alarm_firing" ->
                navController.popBackStack()
        }
    }

    // FGS notification tap-through (SleepTrackingService.EXTRA_OPEN_TRACKING): land straight on
    // the tracking screen so the Wake Up button is always one tap away. Keyed on the activity
    // intent so both cold starts (original intent) and warm taps (MainActivity.onNewIntent ->
    // setIntent) fire it. launchSingleTop keeps an already-open tracking screen from duplicating.
    val activity = LocalContext.current as? ComponentActivity
    val activeIntent = launchIntent ?: activity?.intent
    LaunchedEffect(activeIntent) {
        if (activeIntent?.getBooleanExtra(SleepTrackingService.EXTRA_OPEN_TRACKING, false) == true) {
            activeIntent.removeExtra(SleepTrackingService.EXTRA_OPEN_TRACKING)
            navController.navigate("tracking") {
                launchSingleTop = true
            }
        }
        if (activeIntent?.getBooleanExtra(AlarmReceiver.EXTRA_OPEN_ALARMS, false) == true) {
            activeIntent.removeExtra(AlarmReceiver.EXTRA_OPEN_ALARMS)
            if (isOnboardingCompleted) {
                navController.navigateToTab(Screen.Alarms)
            }
        }
        // Tracking-toggle widget tap-through: HomeScreen owns consuming EXTRA_START_TRACKING,
        // so when the app is warm on another tab, route to Home first WITHOUT removing the
        // extra (R4 P1-1). Leaving it in the intent for a later Home visit started tracking
        // unexpectedly long after the tap.
        if (activeIntent?.getBooleanExtra(SleepTrackingService.EXTRA_START_TRACKING, false) == true) {
            if (isOnboardingCompleted && navController.currentDestination?.route != Screen.Home.route) {
                navController.navigateToTab(Screen.Home)
            }
        }
        // Wind-down reminder tap-through: straight to the toolkit.
        if (activeIntent?.getBooleanExtra(NotificationEngine.EXTRA_OPEN_WIND_DOWN, false) == true) {
            activeIntent.removeExtra(NotificationEngine.EXTRA_OPEN_WIND_DOWN)
            if (isOnboardingCompleted) {
                navController.navigate("wind_down") {
                    launchSingleTop = true
                }
            }
        }
        // Backup-failure tap-through: straight to Data Export & Backup.
        if (activeIntent?.getBooleanExtra(NotificationEngine.EXTRA_OPEN_DATA_EXPORT, false) == true) {
            activeIntent.removeExtra(NotificationEngine.EXTRA_OPEN_DATA_EXPORT)
            if (isOnboardingCompleted) {
                navController.navigate("data_export") {
                    launchSingleTop = true
                }
            }
        }
    }

    Scaffold(
        // App background behind everything. There is deliberately no bottomBar
        // slot: the floating dock overlays content (Box below) instead of
        // reserving a strip, so no slot edge can ever paint a band over
        // scrolled content. Tab screens end with dock clearance inside their
        // own scroll containers.
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            NavHost(
                navController = navController,
                startDestination = startDestination,
                // MainActivity calls enableEdgeToEdge(), so the window no longer resizes when the
                // soft keyboard opens, and Scaffold's default contentWindowInsets covers only the
                // system bars. Without imePadding here the keyboard silently draws over whatever the
                // user is typing into, the NAS host/port/password fields, the alarm label, the
                // morning-review notes. Applied once at the single Scaffold every screen sits inside
                // rather than per-screen.
                modifier = Modifier.fillMaxSize(),
            // Tab switches crossfade (siblings under one bar). Detail pushes slide with the
            // direction of travel (right-to-left in, left-to-right on pop) so the user can
            // tell at a glance whether back returns to a tab or pops a stack.
            enterTransition = {
                val sliding = targetState.destination.route !in bottomNavRoutes &&
                    initialState.destination.route !in bottomNavRoutes
                if (sliding) slideIntoContainer(
                    AnimatedContentTransitionScope.SlideDirection.Left,
                    tween(280)
                ) else fadeIn(tween(220))
            },
            exitTransition = {
                val sliding = targetState.destination.route !in bottomNavRoutes &&
                    initialState.destination.route !in bottomNavRoutes
                if (sliding) slideOutOfContainer(
                    AnimatedContentTransitionScope.SlideDirection.Left,
                    tween(280)
                ) else fadeOut(tween(220))
            },
            popEnterTransition = {
                val sliding = targetState.destination.route !in bottomNavRoutes &&
                    initialState.destination.route !in bottomNavRoutes
                if (sliding) slideIntoContainer(
                    AnimatedContentTransitionScope.SlideDirection.Right,
                    tween(280)
                ) else fadeIn(tween(220))
            },
            popExitTransition = {
                val sliding = targetState.destination.route !in bottomNavRoutes &&
                    initialState.destination.route !in bottomNavRoutes
                if (sliding) slideOutOfContainer(
                    AnimatedContentTransitionScope.SlideDirection.Right,
                    tween(280)
                ) else fadeOut(tween(220))
            }
        ) {
            // Onboarding
            composable("onboarding") {
                OnboardingFlow(
                    onOnboardingComplete = {
                        navController.navigate(Screen.Home.route) {
                            popUpTo("onboarding") { inclusive = true }
                        }
                    },
                    onRestoreFromBackup = {
                        navController.navigate("data_export")
                    }
                )
            }

            // ---- Main tabs ----

            composable(Screen.Home.route) {
                Column {
                    // In-flow banner: it takes layout space above Home instead of
                    // overlaying and clipping the Session Type row underneath it.
                    updateIntegrations.forEach {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            it.HomeBanner(
                                onOpenUpdates = { navController.navigate("updates") },
                                onGoToBackup = { navController.navigate("data_export") }
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                    HomeScreen(
                        onNavigateToTracking = {
                            navController.navigate("tracking") {
                                launchSingleTop = true
                            }
                        },
                        onNavigateToMorningReview = { sessionId ->
                            navController.navigate("morning_review/$sessionId")
                        },
                        onNavigateToSessionDetail = { sessionId ->
                            navController.navigate("session_detail/$sessionId") {
                                launchSingleTop = true
                            }
                        },
                        onNavigateToDebt = { navController.navigate("sleep_debt") },
                        onNavigateToTrends = { navController.navigate("trends") },
                        onNavigateToWindDown = { navController.navigate("wind_down") },
                        // Switch to the Alarms tab instead of pushing it on top of Home:
                        // otherwise Home and Alarms both sit in the stack and the tab bar
                        // could not reliably return to Home.
                        onNavigateToAlarms = { navController.navigateToTab(Screen.Alarms) }
                    )
                    }
                }
            }

            composable(Screen.Habits.route) {
                DailyLogScreen(
                    onNavigateToMedication = { navController.navigate("medication_log") },
                    onNavigateToCorrelations = { navController.navigate("correlation_insights") }
                )
            }

            composable(Screen.History.route) {
                HistoryScreen(
                    onSessionClick = { sessionId ->
                        navController.navigate("session_detail/$sessionId") {
                            launchSingleTop = true
                        }
                    },
                    onNavigateToCircadian = {
                        navController.navigate("circadian_insights")
                    },
                    onNavigateToTrends = {
                        navController.navigate("trends")
                    },
                    onNavigateToVitals = {
                        navController.navigate("vitals")
                    },
                    onNavigateToReports = {
                        navController.navigate("reports")
                    },
                    onAddManualSession = {
                        navController.navigate("manual_session")
                    }
                )
            }

            composable("manual_session") {
                ManualSessionScreen(
                    onBack = { navController.popBackStack() },
                    onSaved = { navController.popBackStack() }
                )
            }

            composable(Screen.Alarms.route) {
                AlarmListScreen(
                    onAddAlarm = { navController.navigate("alarm_edit/-1") },
                    onEditAlarm = { alarm -> navController.navigate("alarm_edit/${alarm.id}") },
                    onHistory = { navController.navigate("alarm_history") }
                )
            }

            composable(Screen.Settings.route) {
                SettingsScreen(
                    onNavigateToWindDownToolkit = { navController.navigate("wind_down") },
                    onNavigateToDataExport = { navController.navigate("data_export") },
                    onNavigateToUpdates = { navController.navigate("updates") },
                    onNavigateToBreathing = { navController.navigate("breathing_exercise") },
                    onNavigateToCognitiveWindDown = { navController.navigate("cognitive_winddown") },
                    onNavigateToADHDCooldown = { navController.navigate("adhd_cooldown") },
                    onNavigateToMenoSurvey = { navController.navigate("meno_survey") },
                    onNavigateToLicenses = { navController.navigate("licenses") },
                    onNavigateToSensorTest = { navController.navigate("sensor_test") }
                )
            }

            composable("sensor_test") {
                SensorTestScreen(onBack = { navController.popBackStack() })
            }

            // ---- Tracking ----

            composable("tracking") {
                TrackingScreen(
                    onTrackingStopped = { sessionId ->
                        navController.navigate("morning_review/$sessionId") {
                            popUpTo("tracking") { inclusive = true }
                        }
                    },
                    onTrackingDiscarded = {
                        navController.popBackStack("tracking", inclusive = true)
                    }
                )
            }

            composable(
                route = "morning_review/{sessionId}",
                arguments = listOf(navArgument("sessionId") { type = NavType.LongType })
            ) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getLong("sessionId") ?: return@composable
                MorningReviewScreen(
                    sessionId = sessionId,
                    onDone = {
                        navController.navigate(Screen.Home.route) {
                            popUpTo(Screen.Home.route) { inclusive = true }
                        }
                    }
                )
            }

            composable(
                route = "session_detail/{sessionId}",
                arguments = listOf(navArgument("sessionId") { type = NavType.LongType })
            ) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getLong("sessionId") ?: return@composable
                SessionDetailScreen(
                    sessionId = sessionId,
                    onBack = {
                        if (!navController.popBackStack()) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    inclusive = false
                                }
                                launchSingleTop = true
                            }
                        }
                    }
                )
            }

            // ---- Alarms ----

            composable(
                route = "alarm_edit/{alarmId}",
                arguments = listOf(navArgument("alarmId") { type = NavType.LongType })
            ) { backStackEntry ->
                val alarmId = backStackEntry.arguments?.getLong("alarmId") ?: -1L
                AlarmEditScreen(
                    alarmId = if (alarmId >= 0) alarmId else 0L,
                    onSaved = { navController.popBackStack() }
                )
            }

            composable("alarm_firing") {
                AlarmFiringScreen(
                    onEpisodeEnded = {
                        // Loop past any duplicate alarm_firing entry: one pop would land on
                        // the copy below with unchanged effect keys and strand the user.
                        while (navController.currentDestination?.route == "alarm_firing") {
                            if (!navController.popBackStack()) break
                        }
                    }
                )
            }

            // ---- Phase 2: Habits detail screens ----

            composable("sleep_debt") {
                SleepDebtDetailScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("medication_log") {
                MedicationLogScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("correlation_insights") {
                CorrelationInsightsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("circadian_insights") {
                CircadianInsightsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // ---- Phase 6: Trends (DATA-03/04) ----

            composable("trends") {
                TrendsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // ---- R2: Vitals dashboard ----

            composable("vitals") {
                VitalsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // ---- R3: Reports (weekly/monthly/year + PDF) ----

            composable("reports") {
                ReportsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // ---- R5: menopause check-in ----

            composable("meno_survey") {
                MenopauseSurveyScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // ---- Phase 5: Wind-down screens ----

            composable("breathing_exercise") {
                BreathingExerciseScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("cognitive_winddown") {
                CognitiveWindDownScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("adhd_cooldown") {
                ADHDCooldownScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // ---- Phase 6+: wind-down toolkit / alarm history / data export ----

            composable("wind_down") {
                WindDownToolkitScreen(
                    onNavigateToBreathing = { navController.navigate("breathing_exercise") },
                    onNavigateToCognitiveWindDown = { navController.navigate("cognitive_winddown") },
                    onNavigateToADHDCooldown = { navController.navigate("adhd_cooldown") },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("alarm_history") {
                AlarmHistoryScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("data_export") {
                DataExportBackupScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable("licenses") {
                LicensesScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // Channel-scoped routes (updates screen only on standalone builds, no-op on store).
            updateIntegrations.forEach {
                it.registerUpdateRoutes(
                    builder = this,
                    onBack = { navController.popBackStack() },
                    onGoToBackup = { navController.navigate("data_export") }
                )
            }
        }

            // Floating dock: overlays the content bottom (no slot reserve), so it
            // can never slice cards with a band. Index from the destination
            // hierarchy so back navigation and deep links move it too, not just taps.
            // Slides up when it appears and away when a route hides it (previously
            // it was composed bare under an if and popped in place). The spring
            // matches the dock bubble's glide spec in SomnBottomBar.
            AnimatedVisibility(
                visible = bottomBarEntered && !hideBottomBar,
                enter = slideInVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                ) { it } + fadeIn(tween(220)),
                exit = slideOutVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                ) { it } + fadeOut(tween(220)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val selectedIndex = bottomNavScreens.indexOfFirst { screen ->
                    currentDestination?.hierarchy?.any {
                        it.route == screen.route
                    } == true
                }.coerceAtLeast(0)
                SomnBottomBar(
                    screens = bottomNavScreens,
                    selectedIndex = selectedIndex,
                    onSelect = { screen -> navController.navigateToTab(screen) },
                    bubbleOnPress = dockBubbleOnPress
                )
            }
        }
    }
}
