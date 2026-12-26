package dev.vic41148.somn.core.data.backup

import dev.vic41148.somn.core.data.repository.BackupRepository
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Locks in the worker-boundary mapping that used to be missing: the workers discarded the
 * typed [BackupRepository.BackupResult] and reported success for failed backups, so
 * WorkManager never retried them.
 */
class BackupWorkerOutcomesTest {

    @Test
    fun `written backup succeeds`() {
        assertEquals(
            WorkerOutcome.SUCCESS,
            localBackupOutcome(BackupRepository.BackupResult.Success)
        )
    }

    @Test
    fun `empty database is a no-op success`() {
        assertEquals(
            WorkerOutcome.SUCCESS,
            localBackupOutcome(BackupRepository.BackupResult.SkippedEmpty)
        )
    }

    @Test
    fun `unconfigured backup folder is a no-op success, failed backup retries`() {
        assertEquals(
            WorkerOutcome.SUCCESS,
            localBackupOutcome(BackupRepository.BackupResult.NoTarget)
        )
        assertEquals(
            WorkerOutcome.RETRY,
            localBackupOutcome(BackupRepository.BackupResult.Failure("folder not writable"))
        )
    }

    @Test
    fun `nas sync retries within budget and fails once retry budget is exhausted`() {
        assertEquals(WorkerOutcome.SUCCESS, nasSyncOutcome(hadFailure = false, runAttemptCount = 0))
        assertEquals(WorkerOutcome.RETRY, nasSyncOutcome(hadFailure = true, runAttemptCount = 0))
        assertEquals(WorkerOutcome.RETRY, nasSyncOutcome(hadFailure = true, runAttemptCount = MAX_NAS_RETRY_ATTEMPTS - 1))
        assertEquals(WorkerOutcome.FAILURE, nasSyncOutcome(hadFailure = true, runAttemptCount = MAX_NAS_RETRY_ATTEMPTS))
        assertEquals(WorkerOutcome.FAILURE, nasSyncOutcome(hadFailure = true, runAttemptCount = MAX_NAS_RETRY_ATTEMPTS + 4))
    }
}
