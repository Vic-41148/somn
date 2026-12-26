package dev.vic41148.somn.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.appcompat.app.AppCompatActivity
import dev.vic41148.somn.app.integration.UpdateIntegration
import dev.vic41148.somn.app.lock.AppLockGate
import dev.vic41148.somn.app.navigation.SleepNavGraph
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.haptic.HapticsManager
import dev.vic41148.somn.core.domain.model.ThemeMode
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import dev.vic41148.somn.core.ui.battery.BatteryExemptionState
import dev.vic41148.somn.core.ui.haptic.ProvideHaptics
import dev.vic41148.somn.core.ui.theme.SomnTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var profileRepository: UserProfileRepository
    @Inject lateinit var preferencesRepository: SomnPreferencesRepository
    @Inject lateinit var hapticsManager: HapticsManager
    @Inject lateinit var updateIntegrations: Set<@JvmSuppressWildcards UpdateIntegration>

    // Observable Intent state so warm taps via onNewIntent trigger Compose navigation
    // effects in SleepNavGraph rather than reading an unobservable Activity.getIntent() (F-46).
    private var latestIntent by mutableStateOf<Intent?>(null)

    override fun onResume() {
        super.onResume()
        // REL-03: OEM power-management layers can silently revoke this exemption after an
        // OTA update, so re-check on every resume rather than only once at onboarding.
        BatteryExemptionState.recheck(this)
    }

    // The tracking FGS notification carries EXTRA_OPEN_TRACKING on its content intent. On a
    // warm tap the activity is already alive, so onNewIntent must refresh the intent property
    //, SleepNavGraph keys an effect on activity.intent, which re-fires and navigates to the
    // tracking screen (cold starts pick the original intent up directly).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        latestIntent = intent
        dev.vic41148.somn.feature.alarm.captcha.tasks.NfcAlarmDispatch.handleIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        latestIntent = intent
        enableEdgeToEdge()
        setContent {
            val useDynamicColor by preferencesRepository.useDynamicColor
                .collectAsState(initial = true)
            val themeMode by preferencesRepository.themeMode
                .collectAsState(initial = ThemeMode.SYSTEM)
            val dockBubbleOnPress by preferencesRepository.dockBubbleOnPress
                .collectAsState(initial = true)
            val darkTheme = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            SomnTheme(darkTheme = darkTheme, dynamicColor = useDynamicColor) {
                val isOnboardingCompleted by profileRepository
                    .observeOnboardingCompleted()
                    .collectAsState(initial = null)

                // Widget tap-through must not auto-start before onboarding: HomeScreen never
                // shows until then, and a stale extra would fire days later on first Home.
                LaunchedEffect(isOnboardingCompleted, latestIntent) {
                    if (isOnboardingCompleted == false) {
                        intent.removeExtra(SleepTrackingService.EXTRA_START_TRACKING)
                        latestIntent?.removeExtra(SleepTrackingService.EXTRA_START_TRACKING)
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    when (isOnboardingCompleted) {
                        null -> {
                            // Loading state while DB query resolves
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                        else -> {
                            // Channel-scoped components that must render above the nav graph:
                            // standalone wraps for haptics + shows the first-launch restore prompt.
                            ProvideHaptics(delegate = hapticsManager) {
                                AppLockGate(preferencesRepository = preferencesRepository) {
                                    SleepNavGraph(
                                        isOnboardingCompleted = isOnboardingCompleted ?: false,
                                        updateIntegrations = updateIntegrations,
                                        dockBubbleOnPress = dockBubbleOnPress,
                                        launchIntent = latestIntent
                                    )
                                    // Inside the lock gate (F-H5): the restore prompt must
                                    // not render or accept taps before authentication.
                                    updateIntegrations.forEach { it.RestorePrompt() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
