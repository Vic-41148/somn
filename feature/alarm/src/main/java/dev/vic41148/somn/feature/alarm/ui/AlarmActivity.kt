package dev.vic41148.somn.feature.alarm.ui

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import dev.vic41148.somn.core.domain.model.AlarmPreferences
import dev.vic41148.somn.core.domain.model.ThemeMode
import dev.vic41148.somn.feature.alarm.captcha.CaptchaTaskRegistry
import dev.vic41148.somn.feature.alarm.captcha.tasks.NFCCaptchaTask
import dev.vic41148.somn.feature.alarm.service.AlarmService
import dev.vic41148.somn.feature.alarm.R
import android.text.format.DateFormat
import dev.vic41148.somn.core.ui.localization.resolve24h
import dev.vic41148.somn.core.ui.theme.SomnTheme
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.flow.first

@AndroidEntryPoint
class AlarmActivity : AppCompatActivity() {

    // Lazy so an alarm ringing during Direct Boot never opens CE DataStore before unlock (F-03).
    @javax.inject.Inject
    lateinit var preferencesRepository: dagger.Lazy<dev.vic41148.somn.core.data.repository.SomnPreferencesRepository>

    private var currentTask: dev.vic41148.somn.feature.alarm.captcha.CaptchaTask? = null

    private var nfcDispatchActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val startFromFallback = startAlarmServiceIfFallback(intent)

        // Defense in depth alongside exported=false: never render the firing UI outside a
        // real alarm episode. The service sets isAlarmFiring before posting the full-screen
        // intent, so a legitimate launch always sees true here. When launched from the
        // fallback notification after a refused background FGS start, we just started the
        // service from this foreground activity and keep the screen open for it.
        if (shouldFinishOnIdle(
                isAlarmFiring = AlarmService.isAlarmFiring.value,
                phase = AlarmService.phase.value,
                startFromFallback = startFromFallback
            )
        ) {
            finish()
            return
        }

        turnScreenOnAndShowOnLockScreen()

        // Intercept back button to prevent accidental dismissal of the alarm
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Do nothing - the user must complete CAPTCHA or press Snooze
            }
        })

        setContent {
            // Direct Boot safety (F-03): DataStore is read only when unlocked inside LaunchedEffect,
            // defaulting safely to system theme until unlock completes.
            var themeMode by remember { mutableStateOf(ThemeMode.SYSTEM) }
            var useDynamicColor by remember { mutableStateOf(true) }
            val darkTheme = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            SomnTheme(darkTheme = darkTheme, dynamicColor = useDynamicColor) {
                // Reading DataStore synchronously (runBlocking) here would block onCreate on the
                // highest-stakes screen in the app. Load it asynchronously instead. The same
                // LaunchedEffect sets this class's `currentTask` field (needed synchronously
                // by onNewIntent's NFC routing) as a side effect once it resolves.
                var loadedTask by remember { mutableStateOf<dev.vic41148.somn.feature.alarm.captcha.CaptchaTask?>(null) }
                var taskReady by remember { mutableStateOf(false) }
                var clockUse24h by remember { mutableStateOf(true) }

                LaunchedEffect(Unit) {
                    val unlocked = dev.vic41148.somn.feature.alarm.service.DirectBootAlarmStore
                        .isUserUnlocked(this@AlarmActivity)
                    if (unlocked) {
                        themeMode = runCatching { preferencesRepository.get().themeMode.first() }
                            .getOrDefault(ThemeMode.SYSTEM)
                        useDynamicColor = runCatching { preferencesRepository.get().useDynamicColor.first() }
                            .getOrDefault(true)
                    }
                    val perAlarmType = AlarmService.currentCaptchaType.first()
                    val globalTaskId = if (unlocked) {
                        preferencesRepository.get().selectedCaptchaTaskId.first()
                    } else {
                        "math"
                    }
                    val qrValue = if (unlocked) {
                        preferencesRepository.get().qrCodeValue.first()
                    } else {
                        null
                    }
                    val nfcAvailable = CaptchaTaskRegistry.isNfcUsable(this@AlarmActivity)
                    val qrCameraAvailable =
                        CaptchaTaskRegistry.isQrCameraAvailable(this@AlarmActivity)
                    val task = CaptchaTaskRegistry.resolveTask(
                        perAlarmType, globalTaskId, qrValue, nfcAvailable, qrCameraAvailable
                    )
                    currentTask = task
                    loadedTask = task
                    clockUse24h = if (unlocked) {
                        resolve24h(
                            preferencesRepository.get().timeFormatPreference.first(),
                            resources.configuration.locales[0],
                            DateFormat.is24HourFormat(this@AlarmActivity)
                        )
                    } else {
                        DateFormat.is24HourFormat(this@AlarmActivity)
                    }
                    this@AlarmActivity.refreshNfcForegroundDispatch()
                    taskReady = true
                }

                if (!taskReady) {
                    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {}
                } else {
                    val phase by AlarmService.phase.collectAsState()
                    LaunchedEffect(phase) {
                        if (phase == AlarmService.AlarmPhase.DISMISSED) finish()
                    }

                    AlarmScreen(
                        currentTask = loadedTask,
                        use24h = clockUse24h,
                        onDismiss = {
                            AlarmService.requestDismiss(this)
                        },
                        onSnooze = {
                            AlarmService.snooze(this)
                            finish()
                        },
                        onConfirmAwake = {
                            AlarmService.confirmAwake(this)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshNfcForegroundDispatch()
    }

    override fun onPause() {
        super.onPause()
        if (nfcDispatchActive) {
            NfcAdapter.getDefaultAdapter(this)?.disableForegroundDispatch(this)
            nfcDispatchActive = false
        }
    }

    /**
     * Foreground NFC dispatch only for an NFC captcha alarm, only with NFC on,
     * and only with a valid pending intent. The old unconditional call with a
     * null pending intent crashed on resume when NFC was disabled, even for
     * alarms that never asked for NFC (#128). A failure here must never crash
     * the ringing screen, so enable errors leave dispatch inactive.
     */
    private fun refreshNfcForegroundDispatch() {
        val adapter = NfcAdapter.getDefaultAdapter(this) ?: return
        val wantsDispatch = adapter.isEnabled && currentTask is NFCCaptchaTask
        if (wantsDispatch && !nfcDispatchActive) {
            val intent = Intent(this, javaClass).apply {
                action = NfcAdapter.ACTION_NDEF_DISCOVERED
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            try {
                adapter.enableForegroundDispatch(this, pendingIntent, null, null)
                nfcDispatchActive = true
            } catch (_: IllegalStateException) {
                nfcDispatchActive = false
            }
        } else if (!wantsDispatch && nfcDispatchActive) {
            adapter.disableForegroundDispatch(this)
            nfcDispatchActive = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startAlarmServiceIfFallback(intent)
        dev.vic41148.somn.feature.alarm.captcha.tasks.NfcAlarmDispatch.handleIntent(
            intent,
            currentTask as? NFCCaptchaTask
        )
    }

    private fun startAlarmServiceIfFallback(launchIntent: Intent?): Boolean {
        if (launchIntent?.getBooleanExtra(
                dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver.EXTRA_START_FROM_FALLBACK,
                false
            ) != true
        ) {
            return false
        }
        launchIntent.removeExtra(
            dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver.EXTRA_START_FROM_FALLBACK
        )
        if (!AlarmService.isAlarmFiring.value) {
            val serviceIntent = dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
                .buildServiceIntent(this, launchIntent)
            runCatching { startForegroundService(serviceIntent) }
        }
        return true
    }

    companion object {
        internal fun shouldFinishOnIdle(
            isAlarmFiring: Boolean,
            phase: AlarmService.AlarmPhase,
            startFromFallback: Boolean
        ): Boolean = !startFromFallback && !isAlarmFiring && phase == AlarmService.AlarmPhase.FIRING
    }

    private fun turnScreenOnAndShowOnLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }
}

@Composable
fun AlarmScreen(
    currentTask: dev.vic41148.somn.feature.alarm.captcha.CaptchaTask?,
    use24h: Boolean = true,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
    onConfirmAwake: () -> Unit
) {
    val phase by AlarmService.phase.collectAsState()
    val wakeConfirmDeadline by AlarmService.wakeConfirmDeadlineMillis.collectAsState()
    val alarmLabel by AlarmService.currentAlarmLabel.collectAsState()
    val canSnooze by AlarmService.canSnooze.collectAsState()
    val currentTime = remember { mutableStateOf(System.currentTimeMillis()) }

    // The code re-keys it by phase. A WAKE-02 re-ring transitions AWAITING_WAKE_CONFIRMATION -> FIRING,
    // which must reset both the captcha's own solved-state and this screen's completion flag.
    var isCaptchaComplete by remember(phase) { mutableStateOf(false) }

    LaunchedEffect(phase) {
        if (phase == AlarmService.AlarmPhase.FIRING) currentTask?.reset()
    }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime.value = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }

    // The alarm's phase transitions used to be an instant cut between two entirely
    // separate Composables. A WAKE-02 re-ring flips AWAITING_WAKE_CONFIRMATION back to
    // FIRING. Dismiss flips FIRING to AWAITING_WAKE_CONFIRMATION. This is the single highest-stakes screen in the
    // app, deliberately calm motion here, not a bounce/overshoot, matching the color system.
    AnimatedContent(
        targetState = phase,
        transitionSpec = {
            fadeIn(animationSpec = tween(400)) togetherWith fadeOut(animationSpec = tween(250))
        },
        label = "alarm_phase_transition"
    ) { targetPhase ->
        if (targetPhase == AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION) {
            WakeConfirmScreen(deadlineMillis = wakeConfirmDeadline, onConfirmAwake = onConfirmAwake)
        } else {
            AlarmFiringContent(
                currentTimeMillis = currentTime.value,
                use24h = use24h,
                alarmLabel = alarmLabel,
                currentTask = currentTask,
                isCaptchaComplete = isCaptchaComplete,
                onCaptchaComplete = { isCaptchaComplete = true },
                canSnooze = canSnooze,
                onSnooze = onSnooze,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun AlarmFiringContent(
    currentTimeMillis: Long,
    use24h: Boolean,
    alarmLabel: String,
    currentTask: dev.vic41148.somn.feature.alarm.captcha.CaptchaTask?,
    isCaptchaComplete: Boolean,
    onCaptchaComplete: () -> Unit,
    canSnooze: Boolean,
    onSnooze: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptics = LocalHapticFeedback.current

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        // Slow, calm breathing pulse for as long as this screen is shown (i.e. the alarm is
        // actively ringing), ambient urgency independent of captcha progress, not a "try me"
        // cue on any specific control. Deliberately gentle: tween easing, no spring/bounce.
        val infiniteTransition = rememberInfiniteTransition(label = "alarm_ringing_pulse")
        val pulseAlpha by infiniteTransition.animateFloat(
            initialValue = 0.75f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1400),
                repeatMode = RepeatMode.Reverse
            ),
            label = "alarm_ringing_pulse_alpha"
        )

        val timeFormatter = remember(use24h) {
            SimpleDateFormat(if (use24h) "HH:mm" else "h:mm a", Locale.getDefault())
        }
        val density = LocalDensity.current
        val imeVisible = WindowInsets.ime.getBottom(density) > 0

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // With the keyboard up the available height shrinks by ~40%: drop the big clock
            // and shrink the spacers so the captcha card (incl. its Submit button) fits
            // above the keyboard instead of being clipped by the weighted Card.
            if (!imeVisible) {
                Text(
                    text = timeFormatter.format(Date(currentTimeMillis)),
                    style = MaterialTheme.typography.displayLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.graphicsLayer { alpha = pulseAlpha }
                )

                Spacer(modifier = Modifier.height(8.dp))
            }

            Text(
                text = alarmLabel.ifEmpty { stringResource(R.string.wake_now) },
                style = MaterialTheme.typography.headlineMedium
            )

            Spacer(modifier = Modifier.height(if (imeVisible) 12.dp else 48.dp))

            if (currentTask != null && !isCaptchaComplete) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    currentTask.TaskUI(onComplete = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCaptchaComplete()
                    })
                }
            } else if (isCaptchaComplete || currentTask == null) {
                Text(
                    text = stringResource(R.string.unlocked),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.headlineSmall
                )
            }

            Spacer(modifier = Modifier.height(if (imeVisible) 12.dp else 48.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                if (canSnooze) {
                    OutlinedButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSnooze()
                        },
                        modifier = Modifier.weight(1f).height(56.dp)
                    ) {
                        Text(stringResource(R.string.snooze))
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                }

                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDismiss()
                    },
                    enabled = isCaptchaComplete,
                    modifier = Modifier.weight(1f).height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(if (isCaptchaComplete) stringResource(R.string.dismiss) else stringResource(R.string.locked))
                }
            }
        }
    }
}

/** WAKE-01: shown after dismiss, before the service fully silences the alarm. WAKE-02 re-rings via [onConfirmAwake]'s deadline lapsing if the user does not respond. */
@Composable
private fun WakeConfirmScreen(deadlineMillis: Long?, onConfirmAwake: () -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }

    val secondsLeft = deadlineMillis?.let { ((it - now) / 1000).coerceAtLeast(0) } ?: 0
    // The WAKE-01 window is the per-alarm wake window in minutes (30 by default). A bare
    // "within 1800s" countdown is unreadable, so render minutes once the window crosses 60s.
    val windowLabel = when {
        secondsLeft >= 60 -> {
            val m = secondsLeft / 60
            val s = secondsLeft % 60
            if (s > 0) "${m}m ${s}s" else "${m}m"
        }
        else -> "${secondsLeft}s"
    }
    val haptics = LocalHapticFeedback.current

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = stringResource(R.string.awake_question),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.wake_confirm, windowLabel),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(48.dp))

            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onConfirmAwake()
                },
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text(stringResource(R.string.i_am_awake))
            }
        }
    }
}
