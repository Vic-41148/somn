package dev.vic41148.somn.core.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.12 (F-B5): outcome-to-status transitions behind the persisted last-backup
 * state. A success resets the failure streak, a skipped empty/no-target backup
 * changes nothing, and the third consecutive failure raises the (rate-limited)
 * alert exactly once per interval.
 */
class BackupStatusTransitionsTest {

    private val now = 1_767_225_600_000L

    @Test
    fun successRecordsTimestampAndResetsFailures() {
        val current = BackupStatus(
            lastSuccessMillis = 100L,
            lastError = "disk full",
            consecutiveFailures = 2,
            lastFailureAlertMillis = 200L
        )

        val (next, shouldAlert) = nextBackupStatus(current, BackupOutcome.Success, now)

        assertEquals(now, next.lastSuccessMillis)
        assertNull(next.lastError)
        assertEquals(0, next.consecutiveFailures)
        assertNull(next.lastFailureAlertMillis)
        assertFalse(shouldAlert)
    }

    @Test
    fun skippedLeavesStatusUnchanged() {
        val current = BackupStatus(
            lastSuccessMillis = 100L,
            lastError = "disk full",
            consecutiveFailures = 2,
            lastFailureAlertMillis = 300L
        )

        val (next, shouldAlert) = nextBackupStatus(current, BackupOutcome.Skipped, now)

        assertEquals(current, next)
        assertFalse(shouldAlert)
    }

    @Test
    fun failureIncrementsAndStoresErrorWithoutAlertBelowThreshold() {
        val current = BackupStatus(consecutiveFailures = 1)

        val (next, shouldAlert) = nextBackupStatus(
            current, BackupOutcome.Failure("folder not writable"), now
        )

        assertEquals(2, next.consecutiveFailures)
        assertEquals("folder not writable", next.lastError)
        assertNull(next.lastSuccessMillis)
        assertFalse(shouldAlert)
    }

    @Test
    fun thirdConsecutiveFailureTriggersAlert() {
        val current = BackupStatus(consecutiveFailures = 2)

        val (next, shouldAlert) = nextBackupStatus(
            current, BackupOutcome.Failure("folder not writable"), now
        )

        assertEquals(3, next.consecutiveFailures)
        assertTrue(shouldAlert)
        assertEquals(now, next.lastFailureAlertMillis)
    }

    @Test
    fun failureWithinAlertIntervalDoesNotRealert() {
        val current = BackupStatus(
            consecutiveFailures = 3,
            lastFailureAlertMillis = now - 60 * 60 * 1000L
        )

        val (next, shouldAlert) = nextBackupStatus(
            current, BackupOutcome.Failure("folder not writable"), now
        )

        assertEquals(4, next.consecutiveFailures)
        assertFalse(shouldAlert)
        assertEquals(now - 60 * 60 * 1000L, next.lastFailureAlertMillis)
    }

    @Test
    fun failureAfterAlertIntervalRealerts() {
        val current = BackupStatus(
            consecutiveFailures = 5,
            lastFailureAlertMillis = now - 25 * 60 * 60 * 1000L
        )

        val (next, shouldAlert) = nextBackupStatus(
            current, BackupOutcome.Failure("folder not writable"), now
        )

        assertEquals(6, next.consecutiveFailures)
        assertTrue(shouldAlert)
        assertEquals(now, next.lastFailureAlertMillis)
    }

    @Test
    fun successAfterAlertStreakRearmsTheAlert() {
        var status = BackupStatus()
        repeat(3) {
            val (next, _) = nextBackupStatus(
                status, BackupOutcome.Failure("boom"), now + it * 1000L
            )
            status = next
        }
        val (afterSuccess, _) = nextBackupStatus(status, BackupOutcome.Success, now + 10_000L)
        status = afterSuccess

        var alertAtThird = false
        repeat(3) { index ->
            val (next, shouldAlert) = nextBackupStatus(
                status, BackupOutcome.Failure("boom again"), now + 20_000L + index * 1000L
            )
            status = next
            if (index == 2) alertAtThird = shouldAlert
        }

        assertEquals(3, status.consecutiveFailures)
        assertTrue(alertAtThird)
    }

    @Test
    fun defaultNotifierAndTrackingPredicateNoOp() {
        BackupFailureNotifier.NONE.onRepeatedBackupFailures(3)
        assertFalse(TrackingActivePredicate.NEVER.isActive())
    }
}
