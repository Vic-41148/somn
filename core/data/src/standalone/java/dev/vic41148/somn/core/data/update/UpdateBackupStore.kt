package dev.vic41148.somn.core.data.update

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.backup.PreUpdateBackupFiles
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the mandatory pre-update snapshot lives. The snapshot itself (a real portable
 * database copy) is kept in app-private storage, which survives an in-place update.
 * When a recovery passphrase is set, an encrypted mirror is also written to visible
 * `Download/Somn/` storage so the user can pick it via the system file picker after
 * a reinstall (Android 10+ Scoped Storage restricts automatic `MediaStore` queries
 * to the installing UID) — plaintext never lands in shared storage.
 *
 * [findLatestPreUpdateBackup] powers the in-place post-update "Restore your data?" prompt.
 */
@Singleton
class UpdateBackupStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: SomnPreferencesRepository,
    private val backupRepository: BackupRepository,
    private val portableCrypto: PortableCrypto
) {

    /** A located backup: display [name] and a readable [file] materialized on the device. */
    data class BackupRef(val name: String, val file: File)

    private val privateBackupDir: File
        get() = File(context.filesDir, "update_backups").apply { mkdirs() }

    /**
     * Installs the freshly-created snapshot into app-private storage. The new file is
     * fully verified (header, integrity check, clean schema) before the previous
     * snapshot is pruned — an unverified copy throws and leaves the previous backup
     * untouched (that is the hard gate).
     */
    suspend fun keepPreUpdateBackup(source: File): File = withContext(Dispatchers.IO) {
        PreUpdateBackupFiles.installVerifiedSnapshot(
            privateBackupDir,
            source,
            source.name,
            verify = backupRepository::isFullyVerifiedPreUpdateSnapshot
        )
    }

    /**
     * Best-effort encrypted mirror of the current database in visible `Download/Somn/`
     * storage so a reinstalling user can select it with the system file picker (`OpenDocument`).
     * Only ever writes when a recovery passphrase is set (the mirror is enveloped under it);
     * failure is logged, never fatal — the private snapshot remains the gate.
     */
    suspend fun mirrorEncryptedSnapshot(): Boolean = withContext(Dispatchers.IO) {
        val passphrase = preferencesRepository.getBackupPassphrase()
            ?.takeIf { it.isNotBlank() } ?: return@withContext false
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val visibleName = "${PreUpdateBackupFiles.SNAPSHOT_PREFIX}$stamp.db.enc"
        val staged = File(context.cacheDir, "preupdate-mirror-$stamp.db.enc")
        try {
            val kek = portableCrypto.deriveKek(passphrase.toCharArray())
            backupRepository.writeEncryptedDatabaseSnapshot(staged, kek)
            if (!staged.exists() || staged.length() == 0L) return@withContext false
            writeVisibleFile(visibleName, staged)
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted pre-update mirror failed (${e.javaClass.simpleName})", e)
            false
        } finally {
            staged.delete()
        }
    }

    /** Locates the most recent pre-update backup: app-private snapshot first, then visible history. */
    suspend fun findLatestPreUpdateBackup(): BackupRef? = withContext(Dispatchers.IO) {
        val names = privateBackupDir.listFiles()?.map { it.name } ?: emptyList()
        val latest = PreUpdateBackupFiles.latestSnapshotName(names)
        if (latest != null) {
            return@withContext BackupRef(latest, File(privateBackupDir, latest))
        }

        val visible = findLatestVisible()
        if (visible != null) return@withContext visible

        null
    }

    private fun writeVisibleFile(name: String, source: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val uri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, VISIBLE_DIRECTORY)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(uri, values) ?: return false
            return try {
                resolver.openOutputStream(itemUri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: error("Could not open visible backup output")
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(itemUri, done, null, null)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Visible pre-update mirror write failed (${e.javaClass.simpleName})", e)
                resolver.delete(itemUri, null, null)
                false
            }
        }
        return try {
            val dir = publicLegacyDir() ?: return false
            if (!dir.exists() && !dir.mkdirs()) return false
            source.copyTo(File(dir, name), overwrite = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Legacy external pre-update mirror unavailable (${e.javaClass.simpleName})")
            false
        }
    }

    // ---- read-only lookup of pre-change visible copies owned by this UID ----

    private fun findLatestVisible(): BackupRef? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val projection = arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.DATE_ADDED
                )
                val selection = "${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
                val args = arrayOf(VISIBLE_DIRECTORY, "$VISIBLE_DIRECTORY%")
                val sort = "${MediaStore.Downloads.DATE_ADDED} DESC"

                var candidate: String? = null
                var candidateDate = Long.MIN_VALUE
                resolver.query(collection, projection, selection, args, sort)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME))
                        val date = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_ADDED))
                        val isCandidate = name.startsWith(PreUpdateBackupFiles.SNAPSHOT_PREFIX)
                        if (isCandidate && date >= candidateDate) {
                            candidate = name
                            candidateDate = date
                        }
                    }
                }
                if (candidate == null) return null
                val uri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val where = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
                val foundUri = resolver.query(uri, arrayOf(MediaStore.Downloads._ID), where, arrayOf(candidate), null)?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(c.getColumnIndexOrThrow(MediaStore.Downloads._ID))
                        android.content.ContentUris.withAppendedId(uri, id)
                    } else null
                }
                if (foundUri == null) return null
                val cache = File(context.cacheDir, candidate)
                resolver.openInputStream(foundUri)?.use { input ->
                    cache.outputStream().use { output -> input.copyTo(output) }
                }
                if (!cache.exists()) return null
                BackupRef(candidate, cache)
            } else {
                val p = publicLegacyDir() ?: return null
                val files = p.listFiles()?.filter {
                    it.name.startsWith(PreUpdateBackupFiles.SNAPSHOT_PREFIX)
                }?.toList() ?: return null
                if (files.isEmpty()) return null
                val newest = files.maxByOrNull { it.lastModified() } ?: return null
                BackupRef(newest.name, newest)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Visible pre-update backup lookup unavailable (${e.javaClass.simpleName})")
            null
        }
    }

    private fun publicLegacyDir(): File? {
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS) ?: return null
        return File(base, "Somn/update_backups")
    }

    private companion object {
        const val TAG = "UpdateBackupStore"
        const val VISIBLE_DIRECTORY = "Download/Somn/"
    }
}

/** Timestamped snapshot filename for the mandatory pre-update backup. */
fun preUpdateSnapshotFileName(now: Long = System.currentTimeMillis()): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
    return "${PreUpdateBackupFiles.SNAPSHOT_PREFIX}$stamp.db"
}