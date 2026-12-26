package dev.vic41148.somn.core.data.backup

import dev.vic41148.somn.core.data.repository.BackupRepository

/** WorkManager-facing outcome of a backup step, kept Android-free so it is unit-testable. */
internal enum class WorkerOutcome { SUCCESS, RETRY, FAILURE }

internal const val MAX_NAS_RETRY_ATTEMPTS = 3

internal fun nasSyncOutcome(hadFailure: Boolean, runAttemptCount: Int): WorkerOutcome =
    when {
        !hadFailure -> WorkerOutcome.SUCCESS
        runAttemptCount < MAX_NAS_RETRY_ATTEMPTS -> WorkerOutcome.RETRY
        else -> WorkerOutcome.FAILURE
    }

/**
 * Maps a silent-backup result to the worker outcome both backup workers share:
 * a written backup succeeds; "no folder configured" is a deliberate fresh-install no-op
 * (retrying cannot fix an unconfigured target); any configured-but-failed write retries
 * with backoff. This replaces the old boundary that discarded the typed [BackupResult]
 * and reported success for every non-throwing outcome.
 */
internal fun localBackupOutcome(result: BackupRepository.BackupResult): WorkerOutcome =
    when (result) {
        is BackupRepository.BackupResult.Success -> WorkerOutcome.SUCCESS
        is BackupRepository.BackupResult.NoTarget -> WorkerOutcome.SUCCESS
        // Nothing to back up yet: retrying cannot create data, and success keeps the
        // periodic schedule instead of burning retries on a fresh install.
        is BackupRepository.BackupResult.SkippedEmpty -> WorkerOutcome.SUCCESS
        is BackupRepository.BackupResult.Failure -> WorkerOutcome.RETRY
    }
