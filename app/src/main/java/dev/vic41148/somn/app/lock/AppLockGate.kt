package dev.vic41148.somn.app.lock

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.ui.components.SecureScreen
import dev.vic41148.somn.feature.alarm.service.AlarmService
import dev.vic41148.somn.feature.alarm.ui.AlarmFiringScreen

internal enum class AppLockState {
    LOADING,
    OPEN,
    RINGING_BYPASS,
    LOCKED
}

/**
 * In-process unlock state: survives configuration changes within the same OS process without
 * persisting across process death via [androidx.compose.runtime.saveable.rememberSaveable].
 */
internal object AppLockSession {
    private var unlocked by mutableStateOf(false)
    val isUnlocked: Boolean get() = unlocked
    fun markUnlocked() {
        unlocked = true
    }

    fun reset() {
        unlocked = false
    }
}

/**
 * [BiometricManager.Authenticators.BIOMETRIC_STRONG] combined with `DEVICE_CREDENTIAL`
 * returns `BIOMETRIC_ERROR_UNSUPPORTED` on API 26–29 (`< R`). Use `BIOMETRIC_WEAK or
 * DEVICE_CREDENTIAL` below Android 11 so PIN/pattern/biometric lock works on minSdk 26+.
 */
internal fun allowedAuthenticatorsForApi(sdkInt: Int): Int =
    if (sdkInt >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }

internal fun resolveAppLockState(
    lockEnabled: Boolean?,
    unlocked: Boolean,
    hasActivity: Boolean,
    canAuthenticate: Boolean,
    alarmActive: Boolean
): AppLockState = when {
    lockEnabled == null -> AppLockState.LOADING
    !lockEnabled || unlocked || !hasActivity -> AppLockState.OPEN
    alarmActive -> AppLockState.RINGING_BYPASS
    !canAuthenticate -> AppLockState.OPEN
    else -> AppLockState.LOCKED
}

/**
 * First gate check (F-H5): gated content may show immediately when the lock is off,
 * the user already unlocked this process, or there is no activity to authenticate
 * against. When locked, content (and anything composed inside it, such as the
 * update restore prompt) stays hidden until authentication passes.
 */
internal fun appLockInitiallyOpen(
    lockEnabled: Boolean,
    unlocked: Boolean,
    hasActivity: Boolean
): Boolean = !lockEnabled || unlocked || !hasActivity

/**
 * Opt-in cold-start gate: when the user enabled app lock, the UI stays behind biometrics
 * or the device credential until unlocked. State lives only in [AppLockSession] (process
 * memory), so process death always re-locks while rotation stays smooth. An actively firing
 * alarm renders only the dismiss surface without exposing private history, and missing OS
 * credentials fail open so no user can be locked out.
 *
 * Accepted-risk note (CodeQL insecure-local-authentication): DEVICE_CREDENTIAL is
 * deliberate — the copy promises "biometrics or your device PIN", and the threat
 * model is casual snooping, not a rooted device (against which no UI gate helps;
 * the database itself is SQLCipher-encrypted at rest regardless).
 */
@Composable
fun AppLockGate(
    preferencesRepository: SomnPreferencesRepository,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val lockEnabled by preferencesRepository.appLockEnabled.collectAsState(initial = null)
    val isAlarmFiring by AlarmService.isAlarmFiring.collectAsState()
    val alarmPhase by AlarmService.phase.collectAsState()
    val alarmActive = isAlarmFiring ||
        alarmPhase == AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION
    val authenticators = remember { allowedAuthenticatorsForApi(Build.VERSION.SDK_INT) }
    val canAuthenticate = remember(activity, authenticators) {
        activity != null &&
            BiometricManager.from(activity).canAuthenticate(authenticators) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    when (
        resolveAppLockState(
            lockEnabled = lockEnabled,
            unlocked = AppLockSession.isUnlocked,
            hasActivity = activity != null,
            canAuthenticate = canAuthenticate,
            alarmActive = alarmActive
        )
    ) {
        AppLockState.LOADING -> {
            // Wait for DataStore to emit the lock setting before composing private content.
            Box(modifier = Modifier.fillMaxSize())
            return
        }
        AppLockState.OPEN -> {
            content()
            return
        }
        AppLockState.RINGING_BYPASS -> {
            // Allow dismissing/snoozing an active alarm without exposing the rest of the app.
            AlarmFiringScreen(onEpisodeEnded = {})
            return
        }
        AppLockState.LOCKED -> Unit
    }

    val fragmentActivity = activity ?: return
    // Only the LOCKED path reaches here (every other state returned above), so
    // the window stays FLAG_SECURE exactly while the credential prompt is up
    // and this screen is in the app-switcher thumbnail. On unlock the state
    // flips to OPEN, this branch leaves composition, and SecureScreen's
    // DisposableEffect clears the flag again for normal content.
    SecureScreen(enabled = true)
    var error by remember { mutableStateOf<String?>(null) }
    val executor = remember(fragmentActivity) { ContextCompat.getMainExecutor(fragmentActivity) }
    val prompt = remember(fragmentActivity) {
        BiometricPrompt(
            fragmentActivity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    AppLockSession.markUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    error = errString.toString()
                }
            }
        )
    }
    val promptInfo = remember(authenticators) {
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(fragmentActivity.getString(R.string.lock_prompt))
            .setSubtitle(fragmentActivity.getString(R.string.lock_subtitle))
            .setAllowedAuthenticators(authenticators)
            .build()
    }

    LaunchedEffect(prompt) {
        prompt.authenticate(promptInfo)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(R.string.lock_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = error ?: stringResource(R.string.lock_details),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = {
            error = null
            prompt.authenticate(promptInfo)
        }) {
            Text(stringResource(R.string.lock_unlock))
        }
    }
}
