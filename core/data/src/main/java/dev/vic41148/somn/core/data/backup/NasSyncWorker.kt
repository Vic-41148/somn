package dev.vic41148.somn.core.data.backup

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.vic41148.somn.core.data.database.dao.AudioEventDao
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.NasConfig
import dev.vic41148.somn.core.domain.model.NasProtocol
import kotlinx.coroutines.flow.first
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

/**
 * WorkManager worker that:
 *  1. Runs local SAF backup (DB + prefs)
 *  2. Uploads un-synced audio clips to NAS (encrypted) as a backup copy
 *  3. Uploads an encrypted DB snapshot
 *
 * Local clips are never deleted here: there is no download path back, so the on-device
 * copy stays the only playable one and clip retention remains the only local deleter.
 */
@HiltWorker
class NasSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val audioEventDao: AudioEventDao,
    private val nasClient: NasClient,
    private val portableCrypto: PortableCrypto,
    private val backupRepository: BackupRepository,
    private val preferencesRepository: SomnPreferencesRepository,
    private val audioClipStore: dev.vic41148.somn.core.data.audio.AudioClipStore
) : CoroutineWorker(appContext, params) {

    companion object {
        const val TAG = "NasSyncWorker"
        const val WORK_NAME = "nas_sync"
        const val KEY_FAILURE_REASON = "failure_reason"
        const val FAILURE_NO_CONFIG = "no_config"
        const val FAILURE_NO_PASSPHRASE = "no_passphrase"
        const val FAILURE_RETRY_EXHAUSTED = "retry_exhausted"
        private const val CLIP_AGE_HOURS = 24L

        fun enqueue(
            context: Context,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
        ): UUID {
            val request = OneTimeWorkRequestBuilder<NasSyncWorker>()
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
            return request.id
        }
    }

    override suspend fun doWork(): Result {
        Log.d(TAG, "NAS sync started")

        // Any step below that was requested but did not complete flips this, so the run ends
        // in retry instead of a false "sync complete". Disabled-by-choice states stay success.
        var hadFailure = false

        // 1. Always run local backup first
        try {
            val result = backupRepository.performSilentBackup()
            when (result) {
                is BackupRepository.BackupResult.Success ->
                    Log.d(TAG, "Local backup complete")
                is BackupRepository.BackupResult.NoTarget ->
                    Log.d(TAG, "No local backup folder configured, skipping local backup")
                is BackupRepository.BackupResult.SkippedEmpty ->
                    Log.d(TAG, "No user data yet, skipping local backup")
                is BackupRepository.BackupResult.Failure ->
                    Log.e(TAG, "Local backup failed: ${result.message}")
            }
            if (localBackupOutcome(result) == WorkerOutcome.RETRY) hadFailure = true
        } catch (e: Exception) {
            Log.e(TAG, "Local backup failed (${e.javaClass.simpleName})")
            hadFailure = true
        }

        // 2. Store flavor is strictly offline: stop after the local SAF backup.
        if (!ChannelNetworkPolicy.NETWORK_ENABLED) {
            Log.d(TAG, "Store flavor: remote NAS sync disabled")
            return when (nasSyncOutcome(hadFailure, runAttemptCount)) {
                WorkerOutcome.SUCCESS -> Result.success()
                WorkerOutcome.RETRY -> Result.retry()
                WorkerOutcome.FAILURE -> Result.failure(workDataOf(KEY_FAILURE_REASON to FAILURE_RETRY_EXHAUSTED))
            }
        }

        // 3. Check if NAS enabled
        val nasEnabled = preferencesRepository.nasEnabled.first()
        if (!nasEnabled) {
            Log.d(TAG, "NAS disabled, skipping remote sync")
            return when (nasSyncOutcome(hadFailure, runAttemptCount)) {
                WorkerOutcome.SUCCESS -> Result.success()
                WorkerOutcome.RETRY -> Result.retry()
                WorkerOutcome.FAILURE -> Result.failure(workDataOf(KEY_FAILURE_REASON to FAILURE_RETRY_EXHAUSTED))
            }
        }

        val config = loadNasConfig() ?: run {
            Log.w(TAG, "NAS enabled but config incomplete")
            return Result.failure(workDataOf(KEY_FAILURE_REASON to FAILURE_NO_CONFIG))
        }

        // Everything leaving the device is encrypted with the user's recovery passphrase, never with
        // the Keystore key, a Keystore-encrypted upload is unreadable the moment the phone is gone,
        // which defeats the point of having an off-device copy.
        val passphrase = preferencesRepository.getBackupPassphrase()
        if (passphrase == null) {
            Log.w(TAG, "NAS enabled but no backup passphrase set. Failing run (uploads would be unrecoverable).")
            return Result.failure(workDataOf(KEY_FAILURE_REASON to FAILURE_NO_PASSPHRASE))
        }
        // Derived once per run: the KDF is deliberately expensive, and a night can produce dozens of
        // clips. Each file still gets its own random data key wrapped under this one.
        val kek = portableCrypto.deriveKek(passphrase.toCharArray())

        // 3. Sync un-synced audio clips
        val cutoff = System.currentTimeMillis() - (CLIP_AGE_HOURS * 3600 * 1000)
        val unsyncedEvents = audioEventDao.getUnsyncedAudioEventsOlderThan(cutoff)
        Log.d(TAG, "Found ${unsyncedEvents.size} un-synced clips")

        var successCount = 0
        for (event in unsyncedEvents) {
            val clipPath = event.clipPath ?: continue
            val clipFile = File(clipPath)
            if (!clipFile.exists()) {
                // File gone, mark synced anyway to avoid retry loops
                audioEventDao.markSynced(event.id)
                continue
            }

            try {
                // Encrypt clip (sealed at-rest clips are decrypted first)
                val plainBytes = audioClipStore.readClipBytes(clipPath)
                val encrypted = portableCrypto.encrypt(plainBytes, kek)

                // Upload
                val remoteName = NasRemotePaths.clip(event.sessionId, clipFile.name)
                val uploaded = nasClient.upload(
                    config, remoteName,
                    ByteArrayInputStream(encrypted),
                    encrypted.size.toLong()
                )

                if (uploaded) {
                    audioEventDao.markSynced(event.id)
                    // Keep the local clip: NAS upload is a backup copy, not offloading. There
                    // is no download path back to the phone, so deleting here would destroy
                    // the only playable copy. Clip retention (age setting) owns local deletion.
                    successCount++
                    Log.d(TAG, "Synced: ${clipFile.name}")
                } else {
                    Log.e(TAG, "Clip upload rejected: ${clipFile.name}")
                    hadFailure = true
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync clip (${e.javaClass.simpleName})")
                hadFailure = true
            }
        }

        // 4. Upload encrypted DB snapshot. The remote name carries this install's ID and
        // the day (F-B2): a fixed name meant a fresh install's first sync replaced the only
        // remote snapshot with its empty database. No remote deletion is attempted — server
        // growth is safer than deleting the wrong object. An empty database uploads nothing.
        try {
            if (!backupRepository.hasUserData()) {
                Log.d(TAG, "No user data yet, skipping DB snapshot upload")
            } else {
                val dbFile = backupRepository.databaseFile()
                if (!dbFile.exists()) {
                    Log.e(TAG, "Database missing at ${dbFile.path}. No snapshot uploaded.")
                    hadFailure = true
                } else {
                    val staging = File.createTempFile("nas-db-snapshot", ".enc", applicationContext.cacheDir)
                    try {
                        // Portable snapshot: a plaintext export enveloped under the recovery key, so it
                        // restores on a fresh install instead of requiring this device's Keystore key.
                        backupRepository.writeEncryptedDatabaseSnapshot(staging, kek)
                        val installId = preferencesRepository.getOrCreateBackupInstallId()
                        val remoteName = "db/" + BackupNaming.nasSnapshotName(
                            installId, java.time.Instant.now()
                        )
                        val uploaded = staging.inputStream().use { encryptedStream ->
                            nasClient.upload(config, remoteName, encryptedStream, staging.length())
                        }
                        if (uploaded) {
                            Log.d(TAG, "DB snapshot uploaded to $remoteName")
                        } else {
                            Log.e(TAG, "DB snapshot upload rejected")
                            hadFailure = true
                        }
                    } finally {
                        staging.delete()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "DB upload failed (${e.javaClass.simpleName})")
            hadFailure = true
        }

        return when (nasSyncOutcome(hadFailure, runAttemptCount)) {
            WorkerOutcome.SUCCESS -> {
                Log.d(TAG, "NAS sync complete. Synced $successCount clips.")
                Result.success()
            }
            WorkerOutcome.RETRY -> {
                Log.e(TAG, "NAS sync incomplete. Synced $successCount clips; retrying remaining work.")
                Result.retry()
            }
            WorkerOutcome.FAILURE -> {
                Log.e(TAG, "NAS sync exhausted retry budget after $runAttemptCount retries.")
                Result.failure(workDataOf(KEY_FAILURE_REASON to FAILURE_RETRY_EXHAUSTED))
            }
        }
    }

    private suspend fun loadNasConfig(): NasConfig? {
        val host = preferencesRepository.nasHost.first()
        if (host.isBlank()) return null
        return NasConfig(
            host = host,
            path = preferencesRepository.nasPath.first(),
            username = preferencesRepository.nasUsername.first(),
            protocol = try {
                NasProtocol.valueOf(preferencesRepository.nasProtocol.first())
            } catch (e: Exception) {
                NasProtocol.WEBDAV
            },
            port = preferencesRepository.nasPort.first(),
            isEnabled = true,
            useHttps = preferencesRepository.nasUseHttps.first()
        )
    }
}
