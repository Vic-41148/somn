package dev.vic41148.somn.core.data.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.StagedRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * High-level orchestration for the update flow: the backup-first gate, the mandatory export backup,
 * download + checksum verification, and the hand-off to the system installer. Shared by the Home
 * banner, the Settings Updates section, and the Updates screen so the safety rules live in exactly
 * one place.
 */
@Singleton
class UpdateFlow @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updateRepository: UpdateRepository,
    private val updateBackupStore: UpdateBackupStore,
    private val backupRepository: BackupRepository,
    private val preferencesRepository: SomnPreferencesRepository
) {

    sealed class Outcome {
        data class Installing(val apk: File) : Outcome()
        data class Failure(val message: String) : Outcome()
        data object NoApk : Outcome()
    }

    /**
     * Spec gate: if the user has neither NAS Sync nor a backup recovery passphrase, the update
     * must surface a one-time "[Set Up Backup] / [Continue Anyway]" interstitial first. Every path
     * that proceeds still takes the mandatory backup regardless - the gate only decides whether we
     * ask first, never whether we protect the data.
     */
    suspend fun backupGateRequiresInterstitial(): Boolean {
        val nasEnabled = preferencesRepository.nasEnabled.first()
        val passphraseSet = !preferencesRepository.getBackupPassphrase().isNullOrBlank()
        return !nasEnabled && !passphraseSet
    }

    /**
     * The mandatory pre-update backup: a real portable database snapshot in
     * app-private storage (survives an in-place update), restorable through the
     * standard database restore so the post-update prompt brings back exactly what
     * was there. Returns the snapshot name, or the failure that must abort the
     * update. With no user data there is nothing to protect: no snapshot is written
     * and the update proceeds (empty string). An encrypted visible mirror is
     * best-effort on top — the private snapshot is the gate.
     */
    suspend fun createBackup(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!backupRepository.hasUserData()) return@runCatching ""
            val dir = File(context.cacheDir, "pre_update").apply { mkdirs() }
            val target = File(dir, preUpdateSnapshotFileName())
            try {
                if (!backupRepository.writeEncryptedPreUpdateSnapshot(target)) {
                    error("Pre-update backup could not be written and verified; update aborted.")
                }
                updateBackupStore.keepPreUpdateBackup(target)
            } finally {
                // Always clean up the temporary cache staging copy; the verified encrypted
                // snapshot remains protected in filesDir/update_backups/ (F-08).
                target.delete()
            }
            runCatching { updateBackupStore.mirrorEncryptedSnapshot() }
            target.name
        }
    }

    /** Downloads → verifies checksum + signer → hands to the system installer. No install
     *  happens on a mismatch: the file is deleted and the failure reported. */
    suspend fun downloadAndInstall(
        release: StagedRelease,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Outcome {
        val url = release.apkUrl ?: return Outcome.NoApk
        val apk = updateRepository.prepareDownloadFile()
        return try {
            updateRepository.downloadApk(url, apk, onProgress)
            updateRepository.verifyChecksum(apk, release.sha256)
            updateRepository.verifySameSigner(apk)
            val failure = launchSystemInstaller(apk)
            if (failure == null) Outcome.Installing(apk) else Outcome.Failure(failure)
        } catch (e: UpdateException) {
            Outcome.Failure(e.message ?: "Download failed.")
        }
    }

    /** Launches the platform installer overlay for [apk], returns the failure, or null on success. */
    fun launchSystemInstaller(apk: File): String? {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                val permIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(permIntent) }
                return "Allow Somn to install updates in system settings, then tap Update again."
            }
            val authorities = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authorities, apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            null
        } catch (e: ActivityNotFoundException) {
            e.message ?: "No installer found on this device."
        } catch (e: Exception) {
            e.message ?: "Could not open the installer."
        }
    }
}