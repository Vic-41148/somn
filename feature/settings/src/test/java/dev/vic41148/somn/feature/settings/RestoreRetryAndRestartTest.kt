package dev.vic41148.somn.feature.settings

import dev.vic41148.somn.core.data.repository.BackupRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun storingTwiceKeepsOnlyTheLatestAttempt() {
        val pending = PendingRestoreRetry()
        pending.store("content://first", "KEY-1")
        pending.store("content://second", null)

        assertEquals(PendingRestoreRetry.Attempt("content://second", null), pending.consume())
    }
}
