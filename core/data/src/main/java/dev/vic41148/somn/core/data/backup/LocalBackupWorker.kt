package dev.vic41148.somn.core.data.backup

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.vic41148.somn.core.data.repository.BackupRepository

/**
 * Flavor-agnostic periodic local backup. The mandatory pre-update backup used to live only inside
 * the standalone self-updater, which silently stripped the safety net from store-channel builds.
 * This job breaks that coupling: it exists in every flavor and keeps a recent DB + preferences
 * snapshot in the user's chosen backup folder around at all times.
 *
 * Deliberately modest: it only writes when the user has granted a backup folder (backupUri), so on
 * a fresh install it no-ops instead of nagging, it touches no install logic and needs no special
 * permission. Running it daily - independent of update events - also protects against crashes or
 * corruption that have nothing to do with updates.
 */
@HiltWorker
class LocalBackupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val backupRepository: BackupRepository
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val result = backupRepository.performSilentBackup()
            if (result is BackupRepository.BackupResult.Failure) {
                Log.e(TAG, "Local backup failed: ${result.message}")
            }
            // Success and NoTarget both complete (NoTarget is the unconfigured fresh-install
            // no-op); Failure retries. The mapping itself is unit-tested in
            // BackupWorkerOutcomesTest.
            when (localBackupOutcome(result)) {
                WorkerOutcome.SUCCESS -> Result.success()
                WorkerOutcome.RETRY -> Result.retry()
                WorkerOutcome.FAILURE -> Result.failure()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // P1-6: WorkManager cancellation (e.g. REPLACE) must propagate, not be
            // swallowed into a retry that races its replacement.
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Local backup failed (${e.javaClass.simpleName})")
            Result.retry()
        }
    }

    companion object {
        const val TAG = "LocalBackupWorker"
        const val WORK_NAME = "local_backup"
        const val INTERVAL_HOURS = 24L
    }
}