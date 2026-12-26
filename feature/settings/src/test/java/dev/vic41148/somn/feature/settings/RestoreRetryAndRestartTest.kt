package dev.vic41148.somn.feature.settings

import dev.vic41148.somn.core.data.repository.BackupRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-R2 / F-R7 wiring in [SettingsViewModel]: a restore that needs a safety-copy
 * destination remembers the attempt (uri + passphrase) so choosing a file retries
 * the same restore, and cancelling it leaves nothing pending. A restart is forced
 * after a successful swap and after any failure that happened once Room was closed;
 * failures before the swap, and the needs-destination pause, must not restart.
 */
class RestoreRetryAndRestartTest {

    // ---- Restart decision (F-R7) ----

    @Test
    fun successfulRestoreRequiresRestart() {
        assertTrue(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.SuccessRestartRequired()
            )
        )
    }

    @Test
    fun failureAfterTheDatabaseClosedRequiresRestart() {
        assertTrue(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.Failure("boom", databaseClosed = true)
            )
        )
    }

    @Test
    fun failureBeforeTheSwapDoesNotRequireRestart() {
        assertFalse(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.Failure("boom", databaseClosed = false)
            )
        )
    }

    @Test
    fun needsSafetyCopyDestinationDoesNotRequireRestart() {
        assertFalse(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.NeedsSafetyCopyDestination
            )
        )
    }

    // ---- Pending retry (F-R2) ----

    @Test
    fun consumeReturnsTheStoredAttemptOnce() {
        val pending = PendingRestoreRetry()
        pending.store("content://backup", "KEY-1")

        assertTrue(pending.hasPending)
        assertEquals(PendingRestoreRetry.Attempt("content://backup", "KEY-1"), pending.consume())
        assertFalse(pending.hasPending)
        assertNull(pending.consume())
    }

    @Test
    fun clearDropsTheAttemptWithoutConsuming() {
        val pending = PendingRestoreRetry()
        pending.store("content://backup", null)
        pending.clear()

        assertFalse(pending.hasPending)
        assertNull(pending.consume())
    }

    @Test
    fun adoptKeyIsPersistedBeforeTheRestartDialogCanAppear() {
        // RV-M5 adopt race: the forced-restart dialog is gated on the adopt offer
        // being cleared, so clearing it before the DataStore write commits would let
        // a fast Restart tap kill the process with the key unpersisted. The persist
        // call must come first in confirmAdoptRestoreKey.
        var dir: java.io.File? = java.io.File(System.getProperty("user.dir"))
        var source: String? = null
        while (dir != null && source == null) {
            val candidate = java.io.File(
                dir,
                "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/SettingsViewModel.kt"
            )
            if (candidate.exists()) source = candidate.readText()
            dir = dir.parentFile
        }
        assertNotNull("SettingsViewModel.kt not found walking up from user.dir", source)
        val fn = source!!.substringAfter("fun confirmAdoptRestoreKey()")
            .substringBefore("fun dismissAdoptRestoreKey()")
        val persistAt = fn.indexOf("preferencesRepository.updateBackupPassphrase(key)")
        val clearAt = fn.indexOf("_adoptRestoreKeyOffer.value = null")
        assertTrue("persist call not found in confirmAdoptRestoreKey", persistAt >= 0)
        assertTrue(
            "adopt offer cleared before the key is persisted (restart race)",
            clearAt > persistAt
        )
    }

    @Test
    fun storingTwiceKeepsOnlyTheLatestAttempt() {
        val pending = PendingRestoreRetry()
        pending.store("content://first", "KEY-1")
        pending.store("content://second", null)

        assertEquals(PendingRestoreRetry.Attempt("content://second", null), pending.consume())
    }
}
