package dev.vic41148.somn.core.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.data.backup.BoundedInputStream
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.SleepDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: SomnPreferencesRepository,
    private val database: SleepDatabase,
    private val portableCrypto: PortableCrypto,
    private val keyManager: dev.vic41148.somn.core.data.database.DatabaseKeyManager
) {
    companion object {
        private const val TAG = "BackupRepository"

        /** Name the DB is written under inside the backup tree. */
        const val DB_BACKUP_NAME = "sleep_tracker.db"
        /** Same payload, passphrase-encrypted. Only one of the two is present in a given backup. */
        const val DB_BACKUP_NAME_ENCRYPTED = "sleep_tracker.db.enc"

        /** Staging cap: databases are megabytes, anything past this is not our backup. */
        const val MAX_RESTORE_BYTES = 256L * 1024 * 1024

        const val PREFS_BACKUP_NAME = "somn_prefs.preferences_pb"

        private const val PREFS_RELATIVE_PATH = "datastore/somn_prefs.preferences_pb"

        /**
         * Every SQLite file starts with these 16 bytes ("SQLite format 3" + NUL), used to
         * reject garbage before overwriting a live DB.
         */
        private val SQLITE_HEADER =
            "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte()
    }

    sealed interface RestoreResult {
        /**
         * DB replaced on disk. The process must restart before Room is reopened.
         * [preRestoreSnapshot] names where the automatic safety copy of the old data went
         * (a backup-folder file name or an app-cache path). Restore aborts with [Failure]
         * instead of replacing anything when that safety copy cannot be written.
         */
        data class SuccessRestartRequired(val preRestoreSnapshot: String? = null) : RestoreResult
        data class Failure(val message: String) : RestoreResult
    }

    sealed interface BackupResult {
        data object Success : BackupResult
        data object NoTarget : BackupResult
        data class Failure(val message: String) : BackupResult
    }

    suspend fun performSilentBackup(): BackupResult = withContext(Dispatchers.IO) {
        // Every early return now reports *why* nothing was written. The old version returned
        // Unit, so a missing folder / revoked grant / failed write still produced a green
        // "Backup successful!" and the newest night silently went missing (K9/F14).
        val backupUriStr = preferencesRepository.backupUri.first()
            ?: return@withContext BackupResult.NoTarget
        val uri = Uri.parse(backupUriStr)
        val documentTree = DocumentFile.fromTreeUri(context, uri)
        if (documentTree == null || !documentTree.canWrite()) {
            return@withContext BackupResult.Failure("the backup folder is not writable")
        }

        // Fold the write-ahead log into the main DB file first. Without this the copy below is a
        // snapshot missing every commit still sitting in -wal, i.e. potentially the entire most
        // recent night.
        checkpointWal()

        val dbFile = databaseFile()
        if (!dbFile.exists()) {
            Log.w(TAG, "Database file missing at ${dbFile.path}. Nothing to back up")
            return@withContext BackupResult.Failure("the database file is missing")
        }

        val passphrase = preferencesRepository.getBackupPassphrase()
        if (passphrase != null) {
            val kek = portableCrypto.deriveKek(passphrase.toCharArray())
            // Envelope a plaintext export, never the live ciphertext file: the envelope
            // must restore on installs holding a different database key.
            val plain = File.createTempFile("backup-plain", ".db", context.cacheDir)
            try {
                exportDecryptedDatabase(plain)
                val written = writeToDocumentTree(documentTree, DB_BACKUP_NAME_ENCRYPTED) { output ->
                    plain.inputStream().use { portableCrypto.encrypt(it, output, kek) }
                }
                if (!written || !documentStartsWithMagic(documentTree, DB_BACKUP_NAME_ENCRYPTED)) {
                    return@withContext BackupResult.Failure("the encrypted backup was not written")
                }
            } finally {
                plain.delete()
            }
            // Drop any plaintext copy left by a pre-passphrase backup so the two do not diverge.
            documentTree.findFile(DB_BACKUP_NAME)?.delete()
        } else {
            // No passphrase yet: write a decrypted plaintext export, never the live file. The
            // live DB is SQLCipher ciphertext under this install's Keystore key, so copying it
            // would produce a "backup" that no reinstall could ever restore. A plaintext export
            // is what restore's blank-key path expects. Off-site sync stays disabled (NAS worker
            // still requires a passphrase).
            val plain = File.createTempFile("backup-plain", ".db", context.cacheDir)
            try {
                exportDecryptedDatabase(plain)
                val written = writeToDocumentTree(documentTree, DB_BACKUP_NAME) { output ->
                    plain.inputStream().use { it.copyTo(output) }
                }
                if (!written || documentLength(documentTree, DB_BACKUP_NAME) <= 0L ||
                    !documentStartsWithSqliteHeader(documentTree, DB_BACKUP_NAME)
                ) {
                    return@withContext BackupResult.Failure("the backup was not written")
                }
            } finally {
                plain.delete()
            }
            // Drop any encrypted copy left from a previous passphrase so the two do not diverge.
            documentTree.findFile(DB_BACKUP_NAME_ENCRYPTED)?.delete()
        }

        val prefsFile = File(context.filesDir, PREFS_RELATIVE_PATH)
        if (prefsFile.exists()) {
            val prefsWritten = writeToDocumentTree(documentTree, PREFS_BACKUP_NAME) { output ->
                prefsFile.inputStream().use { it.copyTo(output) }
            }
            if (!prefsWritten) {
                return@withContext BackupResult.Failure("the preferences backup was not written")
            }
        }

        BackupResult.Success
    }

    /**
     * Restores the sleep database from a previously written backup file.
     *
     * [passphrase] is required for encrypted backups and ignored for plaintext ones. On success the
     * database file has been replaced but the in-memory Room instance is stale, so the caller must
     * restart the process, hence [RestoreResult.SuccessRestartRequired] rather than a bare boolean.
     */
    suspend fun restoreDatabase(
        backupUri: Uri,
        passphrase: String? = null
    ): RestoreResult = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "restore-${System.currentTimeMillis()}.db")
        try {
            val resolver = context.contentResolver

            // Fast reject before a single byte is staged: providers report size up front.
            // Unknown size (-1) still stages, but the bounded copy below caps it.
            val declaredSize = resolver.query(backupUri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else -1L
                } ?: -1L
            if (declaredSize > MAX_RESTORE_BYTES) {
                return@withContext RestoreResult.Failure("Backup file is larger than expected")
            }

            val prefix = resolver.openInputStream(backupUri)?.use { input ->
                ByteArray(SQLITE_HEADER.size).also { buffer ->
                    var offset = 0
                    while (offset < buffer.size) {
                        val read = input.read(buffer, offset, buffer.size - offset)
                        if (read == -1) break
                        offset += read
                    }
                }
            } ?: return@withContext RestoreResult.Failure("Could not open the backup file")

            val encrypted = portableCrypto.isPortableEnvelope(prefix)
            if (encrypted && passphrase.isNullOrBlank()) {
                return@withContext RestoreResult.Failure("This backup is encrypted. Enter your recovery passphrase.")
            }

            // A device-bound Keystore blob from an older Somn names its own failure: no key
            // the user types can ever open it. Everything else stages for validation below,
            // including raw ciphertext backups, which carry no SQLite header by design.
            if (!encrypted && !prefix.startsWithSqliteHeader() && looksLikeLegacyKeystoreBlob(prefix)) {
                return@withContext RestoreResult.Failure(
                    "This backup was encrypted with a device-bound key from an older version of " +
                        "Somn and can only be restored on the device that wrote it. No recovery " +
                        "key can open it."
                )
            }

            resolver.openInputStream(backupUri)?.use { input ->
                staging.outputStream().use { output ->
                    // Bounded on the way in: a lying provider or a corrupt envelope must fail
                    // here, not after filling the disk.
                    val bounded = BoundedInputStream(input, MAX_RESTORE_BYTES)
                    if (encrypted) {
                        portableCrypto.decrypt(bounded, output, passphrase!!.toCharArray())
                    } else {
                        bounded.copyTo(output)
                    }
                }
            } ?: return@withContext RestoreResult.Failure("Could not open the backup file")

            if (staging.length() > MAX_RESTORE_BYTES) {
                return@withContext RestoreResult.Failure("Backup file is larger than expected")
            }

            val key = keyManager.getOrCreatePassphrase()
            val target = databaseFile()
            val plaintextBackup = looksLikeSqlite(staging)
            val rawCiphertextBackup = !plaintextBackup && keyManager.isEncryptedSQLite(staging, key)
            if (!plaintextBackup && !rawCiphertextBackup) {
                return@withContext RestoreResult.Failure(
                    "This file is not a readable Somn backup"
                )
            }
            if (!keyManager.passesIntegrityCheck(staging, if (plaintextBackup) null else key)) {
                return@withContext RestoreResult.Failure(
                    "Backup failed its integrity check and was not restored"
                )
            }

            // Only now is it safe to touch the live database. Keep a copy of the current data
            // first: a replace discards every session recorded after the chosen backup (K7/F13).
            // The safety copy is mandatory: abort before closing or replacing anything when it
            // cannot be written, or a failed snapshot would silently destroy newer nights.
            val preRestoreSnapshot = writePreRestoreSnapshot()
                ?: return@withContext RestoreResult.Failure(
                    "Could not save a safety copy of your current data, so nothing was " +
                        "restored. Free up space and try again."
                )
            checkpointWal()
            database.close()
            if (plaintextBackup) {
                keyManager.importPlaintextCopy(staging)
            } else {
                // Raw ciphertext backup from this install (no-passphrase backups copy the live
                // file). It only opens with this install's key.
                staging.copyTo(target, overwrite = true)
                // The old -wal/-shm describe the *previous* database and would corrupt the restored one.
                File("${target.path}-wal").delete()
                File("${target.path}-shm").delete()
            }

            Log.i(TAG, "Database restored (pre-restore snapshot: ${preRestoreSnapshot ?: "none"})")
            RestoreResult.SuccessRestartRequired(preRestoreSnapshot)
        } catch (e: Exception) {
            Log.e(TAG, "Restore failed (${e.javaClass.simpleName})")
            RestoreResult.Failure(e.message ?: "Restore failed")
        } finally {
            staging.delete()
        }
    }

    /** Resolves the real on-disk database path. */
    internal fun databaseFile(): File = context.getDatabasePath(SleepDatabase.DATABASE_NAME)

    /**
     * Writes a plaintext copy of the live database to [dest].
     *
     * Portable (recovery-key) backups must envelope this export, never the live SQLCipher file:
     * the live file is encrypted with a device-bound key, so an envelope over it cannot be opened
     * after a reinstall or on a new phone - exactly when an off-site backup has to work.
     */
    suspend fun exportDecryptedDatabase(dest: File) = withContext(Dispatchers.IO) {
        checkpointWal()
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, dest)
    }

    /**
     * Writes a portable, recovery-key-encrypted snapshot of the database to [dest].
     *
     * The plaintext export is staged in cache and removed on every path. Callers must use this
     * (rather than enveloping [databaseFile]) or the snapshot will be bound to this install.
     */
    suspend fun writeEncryptedDatabaseSnapshot(dest: File, kek: PortableCrypto.Kek) =
        withContext(Dispatchers.IO) {
            val plain = File.createTempFile("nas-db-plain", ".db", context.cacheDir)
            try {
                exportDecryptedDatabase(plain)
                plain.inputStream().use { input ->
                    dest.outputStream().use { output ->
                        portableCrypto.encrypt(input, output, kek)
                    }
                }
            } finally {
                plain.delete()
            }
        }

    /**
     * Saves a portable copy of the current database before a destructive restore.
     *
     * Prefers the user's selected backup folder so the snapshot is restorable through the
     * app's own file picker; falls back to the app cache. Returns a human-readable location
     * for the success message, or null when no copy could be written.
     */
    suspend fun writePreRestoreSnapshot(): String? = withContext(Dispatchers.IO) {
        try {
            checkpointWal()
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val passphrase = preferencesRepository.getBackupPassphrase()
            val name = if (passphrase != null) {
                "somn-pre-restore-$stamp.db.enc"
            } else {
                "somn-pre-restore-$stamp.db"
            }
            val kek = passphrase?.let { portableCrypto.deriveKek(it.toCharArray()) }

            val tree = preferencesRepository.backupUri.first()
                ?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) }
                ?.takeIf { it.canWrite() }
            if (tree != null) {
                val plain = File.createTempFile("pre-restore-plain", ".db", context.cacheDir)
                try {
                    exportDecryptedDatabase(plain)
                    val written = writeToDocumentTree(tree, name) { output ->
                        if (kek != null) {
                            plain.inputStream().use { portableCrypto.encrypt(it, output, kek) }
                        } else {
                            plain.inputStream().use { it.copyTo(output) }
                        }
                    }
                    if (written) {
                        return@withContext "your backup folder ($name)"
                    }
                } finally {
                    plain.delete()
                }
            }

            val dir = File(context.cacheDir, "pre-restore").apply { mkdirs() }
            val dest = File(dir, name)
            if (kek != null) {
                writeEncryptedDatabaseSnapshot(dest, kek)
            } else {
                exportDecryptedDatabase(dest)
            }
            dest.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Pre-restore snapshot failed", e)
            null
        }
    }

    /**
     * Merges the write-ahead log into the main database file so a plain file copy is a complete,
     * consistent snapshot.
     */
    internal fun checkpointWal() {
        try {
            database.openHelper.writableDatabase
                .query("PRAGMA wal_checkpoint(TRUNCATE)")
                .use { it.moveToFirst() }
        } catch (e: Exception) {
            Log.w(TAG, "WAL checkpoint failed; backup may omit recent writes", e)
        }
    }

    private fun looksLikeSqlite(file: File): Boolean {
        if (file.length() < SQLITE_HEADER.size) return false
        val header = ByteArray(SQLITE_HEADER.size)
        file.inputStream().use { it.read(header) }
        return header.contentEquals(SQLITE_HEADER)
    }

    private fun ByteArray.startsWithSqliteHeader(): Boolean =
        size >= SQLITE_HEADER.size && SQLITE_HEADER.indices.all { this[it] == SQLITE_HEADER[it] }

    /**
     * Recognises the shape written by [dev.vic41148.somn.core.data.backup.EncryptionUtils]: a
     * single IV-length byte followed by that many IV bytes. Only used to explain *why* a file cannot
     * be restored, there is no way to actually decrypt one off-device.
     */
    private fun looksLikeLegacyKeystoreBlob(prefix: ByteArray): Boolean =
        prefix.isNotEmpty() && prefix[0].toInt() == 12

    private fun writeToDocumentTree(
        tree: DocumentFile,
        destName: String,
        write: (java.io.OutputStream) -> Unit
    ): Boolean {
        return try {
            val destDoc = tree.findFile(destName)
                ?: tree.createFile("application/octet-stream", destName)
            if (destDoc == null) {
                Log.e(TAG, "Could not create $destName in the backup tree")
                false
            } else {
                val stream = context.contentResolver.openOutputStream(destDoc.uri, "wt")
                if (stream == null) {
                    Log.e(TAG, "Could not open $destName for writing")
                    false
                } else {
                    stream.use(write)
                    true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed writing to backup tree (${e.javaClass.simpleName})")
            false
        }
    }

    /** Length of a just-written document, 0 when it is missing or unreadable. */
    private fun documentLength(tree: DocumentFile, destName: String): Long =
        try {
            tree.findFile(destName)?.length() ?: 0L
        } catch (e: Exception) {
            Log.e(TAG, "Could not stat $destName (${e.javaClass.simpleName})")
            0L
        }

    /** Re-opens a just-written plaintext backup and checks its SQLite header. */
    private fun documentStartsWithSqliteHeader(tree: DocumentFile, destName: String): Boolean {
        return try {
            val doc = tree.findFile(destName)
            if (doc == null) {
                false
            } else {
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    val prefix = ByteArray(SQLITE_HEADER.size)
                    var offset = 0
                    while (offset < prefix.size) {
                        val read = input.read(prefix, offset, prefix.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    offset == prefix.size && prefix.contentEquals(SQLITE_HEADER)
                } ?: false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not verify $destName (${e.javaClass.simpleName})")
            false
        }
    }

    /** Re-opens a just-written encrypted backup and checks its SOMNBAK1 magic. */
    private fun documentStartsWithMagic(tree: DocumentFile, destName: String): Boolean {
        return try {
            val doc = tree.findFile(destName)
            if (doc == null) {
                false
            } else {
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    val prefix = ByteArray(8)
                    var offset = 0
                    while (offset < prefix.size) {
                        val read = input.read(prefix, offset, prefix.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    offset == prefix.size && portableCrypto.isPortableEnvelope(prefix)
                } ?: false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not verify $destName (${e.javaClass.simpleName})")
            false
        }
    }
}
