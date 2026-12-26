package dev.vic41148.somn.app.lock

import android.os.Build
import androidx.biometric.BiometricManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-H5 & F-24: gated content — including the update restore prompt, which now composes
 * inside [AppLockGate] — must stay in [AppLockState.LOADING] while DataStore is pending,
 * stay hidden when locked, bypass only to the ringing alarm dismiss screen while an alarm
 * is active, and open only when unlocked, disabled, or no credential is enrolled.
 */
class AppLockGatePredicateTest {

    @Test
    fun lockedGateKeepsContentHidden() {
        assertFalse(
            appLockInitiallyOpen(lockEnabled = true, unlocked = false, hasActivity = true)
        )
    }

    @Test
    fun gateOpensWhenLockOffUnlockedOrNoActivity() {
        assertTrue(
            appLockInitiallyOpen(lockEnabled = false, unlocked = false, hasActivity = true)
        )
        assertTrue(
            appLockInitiallyOpen(lockEnabled = true, unlocked = true, hasActivity = true)
        )
        assertTrue(
            appLockInitiallyOpen(lockEnabled = true, unlocked = false, hasActivity = false)
        )
    }

    @Test
    fun pendingDataStoreEmissionStaysInLoadingNeverLeakingContent() {
        assertEquals(
            AppLockState.LOADING,
            resolveAppLockState(
                lockEnabled = null,
                unlocked = false,
                hasActivity = true,
                canAuthenticate = true,
                alarmActive = false
            )
        )
    }

    @Test
    fun activeAlarmBypassesLockForDismissalWithoutOpeningAppContent() {
        assertEquals(
            AppLockState.RINGING_BYPASS,
            resolveAppLockState(
                lockEnabled = true,
                unlocked = false,
                hasActivity = true,
                canAuthenticate = true,
                alarmActive = true
            )
        )
    }

    @Test
    fun missingOsCredentialFailsOpenToAvoidLockout() {
        assertEquals(
            AppLockState.OPEN,
            resolveAppLockState(
                lockEnabled = true,
                unlocked = false,
                hasActivity = true,
                canAuthenticate = false,
                alarmActive = false
            )
        )
    }

    @Test
    fun processSessionResetRelocksOnNewProcessWithoutPersistence() {
        AppLockSession.reset()
        assertFalse(AppLockSession.isUnlocked)
        AppLockSession.markUnlocked()
        assertTrue(AppLockSession.isUnlocked)
        AppLockSession.reset()
        assertFalse(AppLockSession.isUnlocked)
    }

    @Test
    fun api26To29UsesBiometricWeakWithDeviceCredentialWhileApi30PlusUsesStrong() {
        val preR = allowedAuthenticatorsForApi(Build.VERSION_CODES.O)
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            preR
        )
        assertEquals(
            preR,
            allowedAuthenticatorsForApi(Build.VERSION_CODES.Q)
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            allowedAuthenticatorsForApi(Build.VERSION_CODES.R)
        )
    }
}
