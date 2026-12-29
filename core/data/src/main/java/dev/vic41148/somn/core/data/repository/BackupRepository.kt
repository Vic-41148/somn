package dev.vic41148.somn.core.data.repository

import android.content.Context
import androidx.core.content.ContextCompat
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.data.backup.BackupFailureNotifier
import dev.vic41148.somn.core.data.backup.BackupNaming
import dev.vic41148.somn.core.data.backup.BackupOutcome
import dev.vic41148.somn.core.data.backup.BoundedInputStream
import dev.vic41148.somn.core.data.backup.nextBackupStatus
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.backup.RecoveryKeyInput
import dev.vic41148.somn.core.data.backup.LocalBackupWorker
import dev.vic41148.somn.core.data.backup.RestoreSchemaValidator
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.room.Room
import dev.vic41148.somn.core.data.database.ALL_MIGRATIONS
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.R
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class BackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: SomnPreferencesRepository,
    private val database: SleepDatabase,
    private val portableCrypto: PortableCrypto,
    private val keyManager: dev.vic41148.somn.core.data.database.DatabaseKeyManager,
    private val alarmScheduler: AlarmScheduler,
    // Bound in core:notifications (which depends on this module, not the reverse);
    // the default keeps manually-constructed repositories in tests notifier-free.
    private val backupFailureNotifier: BackupFailureNotifier = BackupFailureNotifier.NONE,
    // Bound in the app module from SleepTrackingService state; the default never
    // blocks, keeping manually-constructed repositories in tests working.
    private val trackingActive: dev.vic41148.somn.core.data.backup.TrackingActivePredicate =
        dev.vic41148.somn.core.data.backup.TrackingActivePredicate.NEVER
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

        /** Unique-work name for the alarm-dismiss backup (F-S1); distinct from the periodic job. */
        const val DISMISS_BACKUP_WORK_NAME = "local_backup_dismiss"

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
         * (a backup-folder file name, or null when there was no data worth copying).
         * Restore aborts with [Failure] instead of replacing anything when that safety
         * copy cannot be written. [usedPassphrase] is true when an encrypted backup was
         * opened with a key the user supplied, so the UI can offer to adopt it.
         */
        data class SuccessRestartRequired(
            val preRestoreSnapshot: String? = null,
            val usedPassphrase: Boolean = false,
            /**
             * The exact passphrase form that opened the envelope: the raw input when it
             * matched byte-for-byte, else its normalized recovery-key form. Adoption must
             * persist this — never the raw hand-typed variant — or backups written later
             * would be encrypted behind a key the user's written record cannot open.
             */
            val resolvedPassphrase: String? = null
        ) : RestoreResult

        /**
         * The live database holds data but no safety-copy destination is usable yet
         * (no backup folder, or the folder write did not verify). Nothing was changed:
         * the caller asks the user for a destination and retries with it.
         */
        data object NeedsSafetyCopyDestination : RestoreResult

        /**
         * [databaseClosed] is true when the failure happened after Room was closed for
         * the swap, so the caller must restart the process instead of only showing text.
         */
        data class Failure(val message: String, val databaseClosed: Boolean = false) : RestoreResult
    }

    sealed interface BackupResult {
        data object Success : BackupResult
        data object NoTarget : BackupResult
        /** No user data yet, so nothing was written and nothing may be pruned. */
        data object SkippedEmpty : BackupResult
        data class Failure(val message: String) : BackupResult
    }

    /** Serializes backup writes: alarm dismiss, daily worker, manual and NAS runs race otherwise. */
    private val backupMutex = Mutex()

    /**
     * Runs [block] under the backup mutex. Restore, wipe, and the snapshot exports
     * ([writePreUpdateSnapshot], [writeEncryptedDatabaseSnapshot]) take this lock
     * so no export can read a half-swapped or half-wiped database, nor reopen a
     * database restore has just closed. The mutex is NOT reentrant: [block] must
     * not call [performSilentBackup] or the snapshot exports. The pre-restore
     * safety copy inside restore therefore exports via [exportDecryptedDatabase]
     * directly, and no caller of the snapshot exports holds the lock.
     */
    suspend fun <T> withBackupLock(block: suspend () -> T): T = backupMutex.withLock { block() }

    /**
     * Enqueues the post-alarm-dismiss backup as unique WorkManager work (F-S1) and
     * returns immediately. KEEP means a backup already running is never cancelled;
     * [backupMutex] serialises overlapping runs. Callers on a stopping service must
     * not suspend waiting for the backup itself — see AlarmService.performFullDismiss.
     */
    fun enqueueDismissBackup() {
        val request = OneTimeWorkRequestBuilder<LocalBackupWorker>().build()
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(
                DISMISS_BACKUP_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not enqueue dismiss backup (${e.javaClass.simpleName})", e)
        }
    }

    suspend fun performSilentBackup(): BackupResult = withContext(Dispatchers.IO) {
        // Every failure is a Failure result, never an exception (F-B8): callers include the
        // alarm-dismiss path, where a throw crashes the app right after the alarm stops.
        val result = try {
            backupMutex.withLock { performSilentBackupLocked() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Backup failed (${e.javaClass.simpleName})", e)
            BackupResult.Failure(text(R.string.backup_not_written))
        }
        // 1.12: this is the single choke point, so the persisted last-backup story
        // (and the rate-limited 3-failure alert) is recorded here for every caller.
        recordBackupOutcome(result)
        result
    }

    /**
     * Folds one finished backup outcome into the persisted [BackupStatus] - success
     * timestamps and resets the streak, skipped empty/no-target writes change
     * nothing, failures increment - and fires the notifier when the alert is due.
     * Recording never throws into the caller: a status-write failure must not turn
     * a finished backup into a crash on the alarm-dismiss path.
     */
    private suspend fun recordBackupOutcome(result: BackupResult) {
        try {
            val outcome = when (result) {
                BackupResult.Success -> BackupOutcome.Success
                is BackupResult.Failure -> BackupOutcome.Failure(result.message)
                BackupResult.NoTarget, BackupResult.SkippedEmpty -> BackupOutcome.Skipped
            }
            val current = preferencesRepository.getBackupStatus()
            val (next, shouldAlert) = nextBackupStatus(
                current, outcome, System.currentTimeMillis()
            )
            if (next != current) {
                preferencesRepository.recordBackupStatus(next)
            }
            if (shouldAlert) {
                runCatching { backupFailureNotifier.onRepeatedBackupFailures(next.consecutiveFailures) }
                    .onFailure { error ->
                        Log.w(TAG, "Backup failure alert failed (${error.javaClass.simpleName})")
                    }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not record backup status (${e.javaClass.simpleName})")
        }
    }

    /**
     * Writes one new, install-stamped backup file into the chosen folder.
     *
     * The file name is fresh on every run ([BackupNaming]) and is verified after writing;
     * nothing is overwritten in place. Legacy names (`sleep_tracker.db[.enc]`) and other
     * installs' files are never written or deleted — only this install's files rotate,
     * newest per day (see [BackupNaming.selectPrunable]). An empty database writes
     * nothing and prunes nothing: a fresh install pointed at an old backup folder must
     * not be able to destroy the history it holds.
     */
    internal var resolveDocumentTree: (Context, Uri) -> DocumentFile? = DocumentFile::fromTreeUri

    internal var beforeSilentExportHook: (() -> Unit)? = null

    private suspend fun performSilentBackupLocked(): BackupResult {
        // Every early return reports *why* nothing was written. The old version returned
        // Unit, so a missing folder / revoked grant / failed write still produced a green
        // "Backup successful!" and the newest night silently went missing (K9/F14).
        if (!databaseFile().exists()) {
            // Room creates the file lazily; before first open there is nothing to back up.
            // A missing file alongside user data is only possible after the first open.
            if (hasUserData()) {
                Log.w(TAG, "Database file missing at ${databaseFile().path}. Nothing to back up")
                return BackupResult.Failure(text(R.string.backup_database_missing))
            }
        }
        if (!hasUserData()) {
            Log.i(TAG, "No user data yet; skipping backup write and rotation")
            return BackupResult.SkippedEmpty
        }

        val backupUriStr = preferencesRepository.backupUri.first()
            ?: return BackupResult.NoTarget
        val uri = Uri.parse(backupUriStr)
        val documentTree = resolveDocumentTree(context, uri)
        if (documentTree == null || !documentTree.canWrite()) {
            return BackupResult.Failure(text(R.string.backup_folder_not_writable))
        }

        // Fold the write-ahead log into the main DB file first. Without this the copy below is a
        // snapshot missing every commit still sitting in -wal, i.e. potentially the entire most
        // recent night.
        checkpointWal()
        beforeSilentExportHook?.invoke()

        val passphrase = preferencesRepository.getBackupPassphrase()
        val encrypted = passphrase != null
        val installId = preferencesRepository.getOrCreateBackupInstallId()
        val name = BackupNaming.localName(installId, java.time.Instant.now(), encrypted)

        // Envelope a plaintext export, never the live ciphertext file: the envelope must
        // restore on installs holding a different database key. Without a passphrase the
        // plaintext export is what restore's blank-key path expects.
        val plain = File.createTempFile("backup-plain", ".db", context.cacheDir)
        try {
            exportDecryptedDatabase(plain)
            // RV-M4: always create a brand-new document — never open an existing
            // backup "wt" — and verify the FULL content read back before anything
            // (pruning included) may rely on this write.
            val doc = createNewDocumentInTree(documentTree, name) { output ->
                plain.inputStream().use { input ->
                    if (encrypted) {
                        portableCrypto.encrypt(
                            input, output,
                            portableCrypto.deriveKek(passphrase.toCharArray())
                        )
                    } else {
                        input.copyTo(output)
                    }
                }
            }
            if (doc == null || !verifyWrittenDocument(doc, encrypted, passphrase, plain.length())) {
                doc?.let { runCatching { it.delete() } }
                return if (encrypted) {
                    BackupResult.Failure(text(R.string.backup_encrypted_not_written))
                } else {
                    BackupResult.Failure(text(R.string.backup_not_written))
                }
            }
        } finally {
            plain.delete()
        }

        val prefsFile = File(context.filesDir, PREFS_RELATIVE_PATH)
        if (prefsFile.exists()) {
            // RV-M4: dated prefs copies — the legacy fixed-name file is never
            // opened for writing again, and older dated copies are pruned only
            // after this one verifies byte-for-byte. The name carries this
            // install's ID (P2-12), and the expected digest is captured from the
            // copy stream itself, so a DataStore rewrite of the source file
            // between copy and verify cannot false-fail the verification.
            val prefsName = BackupNaming.prefsName(installId, java.time.Instant.now())
            var copiedDigest: ByteArray? = null
            val prefsDoc = createNewDocumentInTree(documentTree, prefsName) { output ->
                val digesting = java.security.DigestInputStream(
                    prefsFile.inputStream(), java.security.MessageDigest.getInstance("SHA-256")
                )
                digesting.use { input ->
                    input.copyTo(output)
                    copiedDigest = digesting.messageDigest.digest()
                }
            }
            if (prefsDoc == null || copiedDigest == null ||
                !verifyWrittenBytes(prefsDoc, copiedDigest!!)
            ) {
                prefsDoc?.let { runCatching { it.delete() } }
                return BackupResult.Failure(text(R.string.backup_preferences_not_written))
            }
            pruneOldPrefsCopies(documentTree, prefsName, installId)
        }

        pruneOwnBackups(documentTree, installId)
        return BackupResult.Success
    }

    /**
     * True when any history-bearing table holds a row. A fresh install (or a wiped
     * database) has none, and backing that up would overwrite history with an empty
     * database. `user_profile` does not count: onboarding writes that row on every
     * fresh install, so counting it would make this check never fire after onboarding.
     * Untouched built-in rows in `tags` (seeded automatically by [TagRepository.ensureDefaultTags])
     * also do not count, while any custom, renamed, edited, archived, or duplicated tag
     * counts as user data even when `session_tags` is empty (F-07).
     *
     * A failed probe THROWS (never a quiet false/"no data"): every caller turns a
     * throw into a backup/restore failure, whereas a swallowed false would skip a
     * real backup and report success. Callers that must not throw (the update
     * prompt's offer check) catch it themselves.
     */
    suspend fun hasUserData(): Boolean = withContext(Dispatchers.IO) {
        val db = database.openHelper.writableDatabase
        val hasNonTagData = keyManager.knownTables
            .filter { it != "user_profile" && it != "tags" }
            .any { table ->
                db.query("SELECT EXISTS(SELECT 1 FROM \"$table\")").use { cursor ->
                    cursor.moveToFirst() && cursor.getInt(0) == 1
                }
            }
        if (hasNonTagData) return@withContext true

        val seenDefaults = HashSet<DefaultTagSpec>()
        db.query("SELECT name, category, icon, color, isArchived FROM \"tags\"").use { cursor ->
            while (cursor.moveToNext()) {
                val spec = DefaultTagSpec(
                    name = cursor.getString(0),
                    category = cursor.getString(1),
                    icon = cursor.getString(2),
                    color = cursor.getLong(3),
                    isArchived = cursor.getInt(4) != 0
                )
                if (spec !in DEFAULT_TAG_SPECS || !seenDefaults.add(spec)) {
                    return@withContext true
                }
            }
        }
        false
    }

    /**
     * Deletes older dated prefs copies written by this install; the legacy
     * fixed-name file and other installs' copies are never touched (P2-12).
     */
    private fun pruneOldPrefsCopies(tree: DocumentFile, keepName: String, installId: String) {
        try {
            tree.listFiles().forEach { file ->
                val name = file.name
                if (name != null && name != keepName &&
                    BackupNaming.parsePrefsInstallId(name) == installId
                ) {
                    runCatching { file.delete() }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Old prefs-copy pruning failed (${e.javaClass.simpleName})")
        }
    }

    /**
     * Full-content verification of a just-created backup document (RV-M4): reads the
     * whole document back, decrypts it when encrypted, and requires the exact plain
     * length, a SQLite header, and a passing integrity check. A silently short
     * write — header intact, body truncated — fails here instead of being reported
     * successful and pruning the previous good backup.
     */
    private fun verifyWrittenDocument(
        doc: DocumentFile,
        encrypted: Boolean,
        passphrase: String?,
        expectedPlainLength: Long
    ): Boolean {
        val input = try {
            context.contentResolver.openInputStream(doc.uri)
        } catch (e: Exception) {
            Log.w(TAG, "Could not reopen written backup for verification (${e.javaClass.simpleName})")
            null
        } ?: return false
        return verifyDownloadedContent(input, encrypted, passphrase, expectedPlainLength)
    }

    private fun verifyDownloadedContent(
        input: java.io.InputStream,
        encrypted: Boolean,
        passphrase: String?,
        expectedPlainLength: Long
    ): Boolean {
        val tmp = File.createTempFile("verify-written-", ".db", context.cacheDir)
        return try {
            input.use { stream ->
                val bounded = BoundedInputStream(stream, MAX_RESTORE_BYTES)
                tmp.outputStream().use { output ->
                    if (encrypted) {
                        portableCrypto.decrypt(bounded, output, passphrase!!.toCharArray())
                    } else {
                        bounded.copyTo(output)
                    }
                }
            }
            tmp.length() == expectedPlainLength && looksLikeSqlite(tmp) &&
                keyManager.passesIntegrityCheck(tmp, null)
        } catch (e: Exception) {
            Log.w(TAG, "Written backup failed full verification (${e.javaClass.simpleName})")
            false
        } finally {
            tmp.delete()
        }
    }

    /**
     * Byte-for-byte check of a just-written copy against the digest captured while
     * that copy was being written (P2-12) — the destination is re-read and hashed,
     * never the (possibly since-rewritten) source file.
     */
    internal fun verifyWrittenBytes(doc: DocumentFile, expectedDigest: ByteArray): Boolean {
        return try {
            val writtenDigest = context.contentResolver.openInputStream(doc.uri)?.use { input ->
                digestOf(input)
            } ?: return false
            writtenDigest.contentEquals(expectedDigest)
        } catch (e: Exception) {
            Log.w(TAG, "Written copy failed byte verification (${e.javaClass.simpleName})")
            false
        }
    }

    private fun digestOf(input: java.io.InputStream): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            digest.update(buffer, 0, read)
        }
        return digest.digest()
    }

    /** Deletes only this install's rotated-out files; a prune failure never fails the backup. */
    private fun pruneOwnBackups(tree: DocumentFile, installId: String) {
        try {
            val names = tree.listFiles().mapNotNull { it.name }
            val prunable = BackupNaming.selectPrunable(names, installId, java.time.LocalDate.now())
            prunable.forEach { name ->
                if (tree.findFile(name)?.delete() == true) {
                    Log.i(TAG, "Pruned rotated-out backup $name")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Backup rotation failed (${e.javaClass.simpleName})")
        }
    }

    /**
     * True when the chosen folder still holds the legacy plaintext database file from
     * before per-install naming. Current code never deletes it; the UI warns instead.
     */
    suspend fun legacyPlaintextPresent(): Boolean = withContext(Dispatchers.IO) {
        try {
            val uriStr = preferencesRepository.backupUri.first() ?: return@withContext false
            val tree = DocumentFile.fromTreeUri(context, Uri.parse(uriStr)) ?: return@withContext false
            tree.findFile(DB_BACKUP_NAME) != null
        } catch (e: Exception) {
            Log.w(TAG, "Legacy backup check failed (${e.javaClass.simpleName})")
            false
        }
    }

    /**
     * The exact passphrase form that opens the encrypted backup at [backupUri] (raw input
     * or its normalized recovery-key form), or null when none does. Used to verify an
     * existing recovery key the user typed (F-R1) before adopting it, so a typo cannot
     * silently become the active key and lock every future backup behind a key nobody
     * holds — and so adoption persists the form that actually unlocked the envelope.
     * Nothing is changed on disk.
     */
    suspend fun verifyPassphraseAgainstBackup(backupUri: Uri, passphrase: String): String? =
        withContext(Dispatchers.IO) {
            if (passphrase.isBlank()) return@withContext null
            val staging = File(context.cacheDir, "verify-${System.currentTimeMillis()}.db")
            try {
                val resolver = context.contentResolver
                val declaredSize = resolver.query(backupUri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L } ?: -1L
                if (declaredSize > MAX_RESTORE_BYTES) return@withContext null

                val prefix = resolver.openInputStream(backupUri)?.use { input ->
                    ByteArray(8).also { buffer ->
                        var offset = 0
                        while (offset < buffer.size) {
                            val read = input.read(buffer, offset, buffer.size - offset)
                            if (read == -1) break
                            offset += read
                        }
                    }
                } ?: return@withContext null
                if (!portableCrypto.isPortableEnvelope(prefix)) return@withContext null

                // Hand-typed keys may differ in case, dashes, padding, or confusable
                // letters, so try the exact input first, then the normalized form.
                for (candidate in RecoveryKeyInput.candidates(passphrase)) {
                    try {
                        resolver.openInputStream(backupUri)?.use { input ->
                            staging.outputStream().use { output ->
                                portableCrypto.decrypt(
                                    BoundedInputStream(input, MAX_RESTORE_BYTES),
                                    output,
                                    candidate.toCharArray()
                                )
                            }
                        } ?: continue
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        continue
                    }
                    if (looksLikeSqlite(staging) && keyManager.passesIntegrityCheck(staging, null)) {
                        return@withContext candidate
                    }
                }
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Recovery key verification failed (${e.javaClass.simpleName})")
                null
            } finally {
                staging.delete()
            }
        }

    /**
     * Restores the sleep database from a previously written backup file.
     *
     * [passphrase] is required for encrypted backups and ignored for plaintext ones. On success the
     * database file has been replaced but the in-memory Room instance is stale, so the caller must
     * restart the process, hence [RestoreResult.SuccessRestartRequired] rather than a bare boolean.
     */
    open suspend fun restoreDatabase(
        backupUri: Uri,
        passphrase: String? = null,
        safetyCopyDestinationUri: Uri? = null
    ): RestoreResult = withBackupLock {
        restoreDatabaseLocked(backupUri, passphrase, safetyCopyDestinationUri)
    }

    private suspend fun restoreDatabaseLocked(
        backupUri: Uri,
        passphrase: String?,
        safetyCopyDestinationUri: Uri?
    ): RestoreResult = withContext(Dispatchers.IO) {
        // P1-4: never close Room while tracking may still write epochs/clips into it.
        // Enforced here (not only in callers) so every restore entry point — settings,
        // update-restore, future callers — is covered; nothing is touched on refusal.
        if (trackingActive.isActive()) {
            return@withContext RestoreResult.Failure(text(R.string.restore_blocked_tracking_active))
        }
        val staging = File(context.cacheDir, "restore-${System.currentTimeMillis()}.db")
        var databaseClosed = false
        try {
            val resolver = context.contentResolver

            // Fast reject before a single byte is staged: providers report size up front.
            // Unknown size (-1) still stages, but the bounded copy below caps it.
            val declaredSize = resolver.query(backupUri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else -1L
                } ?: -1L
            if (declaredSize > MAX_RESTORE_BYTES) {
                return@withContext RestoreResult.Failure(text(R.string.backup_file_too_large))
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
            } ?: return@withContext RestoreResult.Failure(text(R.string.backup_file_open_failed))

            val encrypted = portableCrypto.isPortableEnvelope(prefix)
            if (encrypted && passphrase.isNullOrBlank()) {
                return@withContext RestoreResult.Failure(text(R.string.backup_passphrase_required))
            }

            // The candidate form that actually opened the envelope (raw or normalized);
            // adoption and the safety copy must use it, never the raw typed variant.
            var winningPassphrase: String? = null
            if (encrypted) {
                // Hand-typed keys may differ in case, dashes, padding, or confusable
                // letters, so try the exact input first, then the normalized form.
                // Each attempt reopens the stream, the previous one is consumed.
                var decrypted = false
                for (candidate in RecoveryKeyInput.candidates(passphrase.orEmpty())) {
                    try {
                        resolver.openInputStream(backupUri)?.use { input ->
                            staging.outputStream().use { output ->
                                // Bounded on the way in: a lying provider or a corrupt
                                // envelope must fail here, not after filling the disk.
                                val bounded = BoundedInputStream(input, MAX_RESTORE_BYTES)
                                portableCrypto.decrypt(bounded, output, candidate.toCharArray())
                            }
                        } ?: return@withContext RestoreResult.Failure(
                            text(R.string.backup_file_open_failed)
                        )
                        decrypted = true
                        winningPassphrase = candidate
                        break
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Wrong candidate or damaged envelope, try the next form.
                    }
                }
                if (!decrypted) {
                    return@withContext RestoreResult.Failure(text(R.string.backup_wrong_recovery_key))
                }
            } else {
                resolver.openInputStream(backupUri)?.use { input ->
                    staging.outputStream().use { output ->
                        val bounded = BoundedInputStream(input, MAX_RESTORE_BYTES)
                        bounded.copyTo(output)
                    }
                } ?: return@withContext RestoreResult.Failure(text(R.string.backup_file_open_failed))
            }

            if (staging.length() > MAX_RESTORE_BYTES) {
                return@withContext RestoreResult.Failure(text(R.string.backup_file_too_large))
            }

            val key = keyManager.getOrCreatePassphrase()
            val target = databaseFile()
            val plaintextBackup = looksLikeSqlite(staging)
            val rawCiphertextBackup = !plaintextBackup && keyManager.isEncryptedSQLite(staging, key)
            if (!plaintextBackup && !rawCiphertextBackup) {
                // Only classify as a legacy Keystore blob after isEncryptedSQLite has failed
                // (F-42): a valid raw SQLCipher ciphertext can legitimately start with 0x0C.
                val failureRes = invalidBackupFailureRes(encrypted, prefix)
                return@withContext RestoreResult.Failure(text(failureRes))
            }
            if (!keyManager.passesIntegrityCheck(staging, if (plaintextBackup) null else key)) {
                return@withContext RestoreResult.Failure(
                    text(R.string.backup_integrity_failed)
                )
            }

            // Schema gate (F-R3), still before anything live is touched: a file from a
            // newer app version would crash-loop Room, and version 0/1 would take the
            // destructive migration path and wipe the data just restored.
            val schemaInfo = keyManager.readSchemaInfo(
                staging, if (plaintextBackup) null else key
            ) ?: return@withContext RestoreResult.Failure(text(R.string.backup_invalid))
            when (
                RestoreSchemaValidator.validate(
                    schemaInfo.first, schemaInfo.second, SleepDatabase.SCHEMA_VERSION
                )
            ) {
                RestoreSchemaValidator.Rejection.TOO_NEW ->
                    return@withContext RestoreResult.Failure(text(R.string.backup_schema_too_new))
                RestoreSchemaValidator.Rejection.TOO_OLD ->
                    return@withContext RestoreResult.Failure(text(R.string.backup_schema_too_old))
                RestoreSchemaValidator.Rejection.MISSING_TABLES ->
                    return@withContext RestoreResult.Failure(text(R.string.backup_schema_invalid))
                null -> Unit
            }

            // RV-M1: open the staged copy with Room itself before the swap. Version
            // and table names alone pass files whose columns Room would reject on
            // every launch after the forced restart; Room-open (which also migrates
            // the staged copy) plus a current-schema column check refuse those here,
            // while nothing live has been touched yet.
            if (!validateStagedCopyWithRoom(staging, if (plaintextBackup) null else key)) {
                return@withContext RestoreResult.Failure(text(R.string.backup_invalid))
            }

            // Only now is it safe to touch the live database. Keep a copy of the current data
            // first: a replace discards every session recorded after the chosen backup (K7/F13).
            // The safety copy is mandatory when there is data: ask for a destination or abort
            // before closing or replacing anything (F-R2).
            val preRestoreSnapshot = when (
                val outcome = writePreRestoreSnapshot(
                    safetyCopyDestinationUri, winningPassphrase ?: passphrase
                )
            ) {
                is PreRestoreOutcome.Written -> outcome.location
                PreRestoreOutcome.SkippedNoData -> null
                PreRestoreOutcome.NeedsDestination ->
                    return@withContext RestoreResult.NeedsSafetyCopyDestination
                PreRestoreOutcome.Failed ->
                    return@withContext RestoreResult.Failure(
                        text(R.string.backup_safety_copy_failed)
                    )
            }
            cancelCurrentAlarmsBeforeSwap()
            checkpointWal()
            database.close()
            databaseClosed = true
            if (plaintextBackup) {
                keyManager.importPlaintextCopy(staging)
            } else {
                // Raw ciphertext backup from this install (no-passphrase backups copy the live
                // file). It only opens with this install's key. Copy to a temp file, verify,
                // then rename over the live file (F-R10): never delete the live DB first.
                val tmp = File(target.parent, "${target.name}.restore-tmp")
                try {
                    staging.copyTo(tmp, overwrite = true)
                    if (!keyManager.isEncryptedSQLite(tmp, key)) {
                        return@withContext RestoreResult.Failure(
                            text(R.string.backup_invalid), databaseClosed = true
                        )
                    }
                    if (!tmp.renameTo(target)) {
                        throw java.io.IOException("Could not move the restored database into place")
                    }
                } finally {
                    tmp.delete()
                }
                // The old -wal/-shm/-journal describe the *previous* database and would
                // corrupt the restored one (P2-15: journal included, like every other
                // swap path).
                File("${target.path}-wal").delete()
                File("${target.path}-shm").delete()
                File("${target.path}-journal").delete()
            }

            Log.i(TAG, "Database restored (pre-restore snapshot: ${preRestoreSnapshot ?: "none"})")
            RestoreResult.SuccessRestartRequired(
                preRestoreSnapshot,
                usedPassphrase = encrypted && !passphrase.isNullOrBlank(),
                resolvedPassphrase = winningPassphrase
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Restore failed (${e.javaClass.simpleName})")
            RestoreResult.Failure(text(R.string.restore_failed), databaseClosed = databaseClosed)
        } finally {
            staging.delete()
            File("${staging.path}-wal").delete()
            File("${staging.path}-shm").delete()
            File("${staging.path}-journal").delete()
        }
    }

    /**
     * Opens [staging] as a Room database (migrating it in place — it is a temp copy)
     * and checks its tables carry exactly the current schema's columns. [rawKey] is
     * non-null for raw SQLCipher candidates, null for plaintext ones. Any failure —
     * Room validation, a missing migration, a column mismatch — returns false.
     */
    private fun validateStagedCopyWithRoom(staging: File, rawKey: ByteArray?): Boolean {
        val builder = Room.databaseBuilder(context, SleepDatabase::class.java, staging.absolutePath)
            .addMigrations(*ALL_MIGRATIONS)
        if (rawKey != null) {
            builder.openHelperFactory(net.zetetic.database.sqlcipher.SupportOpenHelperFactory(rawKey))
        }
        val stagedDb = builder.build()
        return try {
            val db = stagedDb.openHelper.writableDatabase
            db.query("SELECT COUNT(*) FROM sqlite_master").use { it.moveToFirst() }
            keyManager.currentTableColumns.all { (table, expectedColumns) ->
                val actual = db.query("PRAGMA table_info(\"$table\")").use { cursor ->
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
                actual == expectedColumns
            }
        } catch (e: Exception) {
            Log.w(TAG, "Staged backup failed Room validation (${e.javaClass.simpleName})")
            false
        } finally {
            runCatching { stagedDb.close() }
        }
    }

    /**
     * Cancels every alarm the current (about to be replaced) database has armed (F-R8).
     * Restart only re-arms alarms found in the restored database; a PendingIntent left
     * over from the old data would still fire for an alarm that no longer exists.
     * Best-effort per alarm: one failed cancel must not stop the others, and a failed
     * query must not abort a restore whose safety copy already succeeded.
     */
    private suspend fun cancelCurrentAlarmsBeforeSwap() {
        try {
            database.alarmDao().observeAll().first().forEach { alarm ->
                runCatching { alarmScheduler.cancel(alarm.id) }
                    .onFailure { error ->
                        Log.w(TAG, "Could not cancel alarm ${alarm.id} before restore (${error.javaClass.simpleName})")
                    }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not list alarms to cancel before restore (${e.javaClass.simpleName})")
        }
        runCatching { alarmScheduler.cancelAllSnoozes() }
        runCatching { alarmScheduler.clearDirectBootMirror() }
    }

    /**
     * Deletes every backup copy Somn itself holds (F-X4, RV-M2): the pre-update
     * snapshot dir, its cache staging dir, backup staging temps and materialized
     * visible copies in cache, all clip files (referenced or orphaned) in the clip
     * dirs, and the encrypted visible mirror in Downloads (`somn-preupdate-*` in
     * `Download/Somn/`) that the update flow wrote — that one matters because the
     * restore prompt would otherwise offer the wiped data straight back. Call after
     * the database wipe so a failure before this point leaves rows and files
     * consistent. Copies outside app storage that the user manages themselves —
     * the chosen backup folder, NAS, Health Connect, their own Downloads exports —
     * are deliberately untouched, and crash logs stay per PRIVACY.md.
     */
    /**
     * Returns false when any file/dir could not be deleted, so the wipe caller can
     * warn honestly instead of reporting a clean deletion over leftover recordings
     * or snapshots (P1-5). A path that does not exist counts as deleted.
     */
    suspend fun deleteAppStorageBackupCopies(): Boolean = withContext(Dispatchers.IO) {
        var allDeleted = true
        fun deleteTree(file: File) {
            if (file.exists() && !file.deleteRecursively()) allDeleted = false
        }
        deleteTree(File(context.filesDir, "update_backups"))
        deleteTree(File(context.cacheDir, "pre_update"))
        listOf("sleep_talk", "sleep_snore", "sleep_cough", "sleep_events").forEach { name ->
            deleteTree(File(context.filesDir, name))
        }
        val stagingPrefixes = listOf(
            "backup-plain", "nas-db-plain", "pre-restore-plain", "restore-", "verify-",
            "nas-db-snapshot", "preupdate-", "somn-preupdate-", "somn-export-", "play_"
        )
        context.cacheDir.listFiles()?.forEach { file ->
            if (stagingPrefixes.any { file.name.startsWith(it) } && !file.delete()) {
                Log.w(TAG, "Wipe could not delete staging file ${file.name}")
                allDeleted = false
            }
        }
        if (!deleteVisiblePreUpdateMirrors()) allDeleted = false
        allDeleted
    }

    /** Deletes the visible-storage mirrors the update flow wrote (`somn-preupdate-*`). */
    private fun deleteVisiblePreUpdateMirrors(): Boolean {
        var allDeleted = true
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val uri = android.provider.MediaStore.Downloads.getContentUri(
                    android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
                )
                val ids = mutableListOf<Long>()
                context.contentResolver.query(
                    uri,
                    arrayOf(android.provider.MediaStore.Downloads._ID),
                    "${android.provider.MediaStore.Downloads.RELATIVE_PATH} = ? AND " +
                        "${android.provider.MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                    arrayOf("Download/Somn/", "somn-preupdate-%"),
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext()) ids.add(cursor.getLong(0))
                }
                ids.forEach { id ->
                    val deleted = runCatching {
                        context.contentResolver.delete(
                            android.content.ContentUris.withAppendedId(uri, id), null, null
                        ) > 0
                    }.getOrDefault(false)
                    if (!deleted) allDeleted = false
                }
            } else {
                val base = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOCUMENTS
                ) ?: return true
                val dir = java.io.File(base, "Somn/update_backups")
                dir.listFiles()
                    ?.filter { it.name.startsWith(dev.vic41148.somn.core.data.backup.PreUpdateBackupFiles.SNAPSHOT_PREFIX) }
                    ?.forEach { file -> if (!file.delete()) allDeleted = false }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Visible mirror sweep failed (${e.javaClass.simpleName})")
            allDeleted = false
        }
        return allDeleted
    }

    /** Resolves the real on-disk database path. */
    internal fun databaseFile(): File = context.getDatabasePath(SleepDatabase.DATABASE_NAME)

    private fun text(resourceId: Int): String = ContextCompat.getString(context, resourceId)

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
     * Writes an encrypted (SQLCipher) pre-update snapshot of the live database to [dest].
     * Plaintext SQLite bytes are never written to disk: the live SQLCipher database is
     * checkpointed, copied, and verified with this install's key (which survives in-place
     * updates) before renaming into place. Restorable via [restoreDatabase] without asking
     * the user for a recovery passphrase (F-08).
     */
    suspend fun writeEncryptedPreUpdateSnapshot(dest: File): Boolean = withBackupLock {
        withContext(Dispatchers.IO) {
            if (!hasUserData()) return@withContext false
            val live = databaseFile()
            if (!live.exists() || live.length() == 0L) return@withContext false
            val key = keyManager.getOrCreatePassphrase()
            val staged = File(dest.parentFile, "${dest.name}.writing")
            try {
                // A busy checkpoint must never produce a snapshot: the copy would pass
                // verification as an older consistent state while silently dropping
                // committed WAL frames. Retry briefly (a reader transaction usually
                // ends quickly), then abort without writing anything.
                var checkpointed = false
                repeat(5) { attempt ->
                    checkpointed = checkpointWal()
                    if (!checkpointed && attempt < 4) kotlinx.coroutines.delay(50)
                }
                if (!checkpointed) {
                    Log.e(
                        TAG,
                        "Encrypted pre-update snapshot aborted: WAL checkpoint stayed busy; nothing written."
                    )
                    return@withContext false
                }
                dest.parentFile?.mkdirs()
                live.copyTo(staged, overwrite = true)
                if (!isFullyVerifiedEncryptedSnapshot(staged, key)) {
                    staged.delete()
                    Log.e(TAG, "Encrypted pre-update snapshot failed full verification; nothing written.")
                    return@withContext false
                }
                if (!staged.renameTo(dest)) {
                    staged.copyTo(dest, overwrite = true)
                    staged.delete()
                    if (!isFullyVerifiedEncryptedSnapshot(dest, key)) {
                        dest.delete()
                        Log.e(
                            TAG,
                            "Encrypted pre-update snapshot copy fallback failed verification; nothing written."
                        )
                        return@withContext false
                    }
                }
                dest.exists() && dest.length() > 0L
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Encrypted pre-update snapshot failed (${e.javaClass.simpleName})", e)
                staged.delete()
                false
            }
        }
    }

    /**
     * Writes the mandatory pre-update snapshot: a real portable database copy at
     * [dest] (plaintext, staged in app-private storage by the caller), restorable
     * through [restoreDatabase] so a post-update restore brings back exactly what
     * was there. Returns false — writing nothing — when the database holds no user
     * data, and false (with [dest] absent or untouched) when the export cannot be
     * fully verified (header, integrity check, clean schema — not header alone).
     * The stage-then-rename avoids leaving a partial file at [dest], and the
     * rename-failure copy fallback is fully verified at [dest] before it counts.
     * Runs under the backup lock: it checkpoints and reads the live database, so
     * a concurrent restore/wipe must not be able to swap or clear it mid-export.
     * Callers must not already hold the lock (it is not reentrant); the internal
     * safety-copy export during restore calls [exportDecryptedDatabase] directly.
     */
    suspend fun writePreUpdateSnapshot(dest: File): Boolean = withBackupLock {
        withContext(Dispatchers.IO) {
            if (!hasUserData()) return@withContext false
            val staged = File(dest.parentFile, "${dest.name}.writing")
            try {
                exportDecryptedDatabase(staged)
                if (!isFullyVerifiedPlaintextSnapshot(staged)) {
                    staged.delete()
                    Log.e(TAG, "Pre-update snapshot failed full verification; nothing written.")
                    return@withContext false
                }
                dest.parentFile?.mkdirs()
                if (!staged.renameTo(dest)) {
                    staged.copyTo(dest, overwrite = true)
                    staged.delete()
                    if (!isFullyVerifiedPlaintextSnapshot(dest)) {
                        dest.delete()
                        Log.e(
                            TAG,
                            "Pre-update snapshot copy fallback failed full verification; nothing written."
                        )
                        return@withContext false
                    }
                }
                dest.exists() && dest.length() > 0L
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Pre-update snapshot failed (${e.javaClass.simpleName})", e)
                staged.delete()
                false
            }
        }
    }

    /**
     * Writes a portable, recovery-key-encrypted snapshot of the database to [dest].
     *
     * The plaintext export is staged in cache and removed on every path. Callers must use this
     * (rather than enveloping [databaseFile]) or the snapshot will be bound to this install.
     */
    suspend fun writeEncryptedDatabaseSnapshot(dest: File, kek: PortableCrypto.Kek) =
        // Under the backup lock like every other live-database export: a concurrent
        // restore/wipe must not swap or clear the database mid-export (or have its
        // just-closed handle reopened here). Callers must not already hold the
        // lock (it is not reentrant) — NAS sync and the update mirror do not.
        withBackupLock {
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
        }

    /** Outcome of [writePreRestoreSnapshot]; see that function for the meanings. */
    private sealed interface PreRestoreOutcome {
        data class Written(val location: String) : PreRestoreOutcome
        data object SkippedNoData : PreRestoreOutcome
        data object NeedsDestination : PreRestoreOutcome
        data object Failed : PreRestoreOutcome
    }

    /**
     * Saves a portable copy of the current database before a destructive restore (F-R2).
     *
     * There is no user data to lose on a fresh install, so the copy is skipped. Otherwise
     * the copy goes to the user-chosen [destinationUri] when given, else to the selected
     * backup folder — and the written file is verified (length plus envelope/SQLite
     * header) before it counts. When neither destination is usable the outcome is
     * [PreRestoreOutcome.NeedsDestination] so the caller can ask the user for a file via
     * `CreateDocument` and retry; nothing in app-private cache is ever treated as the
     * safety copy, because the user cannot reach it later.
     */
    private suspend fun writePreRestoreSnapshot(
        destinationUri: Uri?,
        enteredPassphrase: String?
    ): PreRestoreOutcome =
        withContext(Dispatchers.IO) {
            try {
                if (!hasUserData()) return@withContext PreRestoreOutcome.SkippedNoData
                checkpointWal()
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                // The safety copy protects the data this restore replaces, so encrypt
                // it with the passphrase just entered for the restore when there is
                // one — that is the key the user demonstrably holds right now.
                val passphrase = enteredPassphrase?.takeIf { it.isNotBlank() }
                    ?: preferencesRepository.getBackupPassphrase()
                val unique = BackupNaming.uniqueSuffix()
                val name = if (passphrase != null) {
                    "somn-pre-restore-$stamp-$unique.db.enc"
                } else {
                    "somn-pre-restore-$stamp-$unique.db"
                }
                val kek = passphrase?.let { portableCrypto.deriveKek(it.toCharArray()) }

                val plain = File.createTempFile("pre-restore-plain", ".db", context.cacheDir)
                try {
                    exportDecryptedDatabase(plain)
                    val writePayload: (java.io.OutputStream) -> Unit = { output ->
                        if (kek != null) {
                            plain.inputStream().use { portableCrypto.encrypt(it, output, kek) }
                        } else {
                            plain.inputStream().use { it.copyTo(output) }
                        }
                    }

                    if (destinationUri != null) {
                        val written = try {
                            context.contentResolver.openOutputStream(destinationUri, "wt")
                                ?.use(writePayload) != null
                        } catch (e: Exception) {
                            Log.w(TAG, "Safety copy write to chosen file failed (${e.javaClass.simpleName})")
                            false
                        }
                        val verified = written && try {
                            val input = context.contentResolver.openInputStream(destinationUri)
                            input != null && verifyDownloadedContent(
                                input, kek != null, passphrase, plain.length()
                            )
                        } catch (e: Exception) {
                            false
                        }
                        return@withContext if (verified) {
                            PreRestoreOutcome.Written("the file you chose")
                        } else {
                            PreRestoreOutcome.Failed
                        }
                    }

                    val tree = preferencesRepository.backupUri.first()
                        ?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) }
                        ?.takeIf { it.canWrite() }
                    if (tree != null) {
                        // RV-M4: create-new + full-content verification, as for backups.
                        val doc = createNewDocumentInTree(tree, name, writePayload)
                        val verified = doc != null &&
                            verifyWrittenDocument(doc, kek != null, passphrase, plain.length())
                        if (verified) {
                            return@withContext PreRestoreOutcome.Written("your backup folder ($name)")
                        }
                        doc?.let { runCatching { it.delete() } }
                        // Folder present but the write did not verify: offer a chosen
                        // file instead of aborting outright.
                    }
                    PreRestoreOutcome.NeedsDestination
                } finally {
                    plain.delete()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Pre-restore snapshot failed", e)
                PreRestoreOutcome.Failed
            }
        }

    /**
     * Merges the write-ahead log into the main database file so a plain file copy is a complete,
     * consistent snapshot. Returns true only when the checkpoint ran to completion
     * (`busy == 0`): a busy result means a reader still holds WAL frames that a raw
     * file copy would silently omit, so snapshot callers must retry or abort instead
     * of writing a stale-but-verifiable copy.
     */
    internal fun checkpointWal(): Boolean {
        return try {
            val complete = database.openHelper.writableDatabase
                .query("PRAGMA wal_checkpoint(TRUNCATE)")
                .use { cursor -> cursor.moveToFirst() && cursor.getInt(0) == 0 }
            if (!complete) {
                Log.w(TAG, "WAL checkpoint busy; recent writes may not be in the main file yet")
            }
            complete
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "WAL checkpoint failed; backup may omit recent writes", e)
            false
        }
    }

    /**
     * Full verification of a plaintext snapshot file: non-empty, SQLite header, a
     * passing `PRAGMA integrity_check`, and a clean schema (known tables only).
     * This — not the header alone — is what gates installing a pre-update
     * snapshot over the previous one.
     */
    fun isFullyVerifiedPlaintextSnapshot(file: File): Boolean =
        file.exists() && file.length() > 0L && looksLikeSqlite(file) &&
            keyManager.passesIntegrityCheck(file, null)

    /**
     * Full verification of an encrypted SQLCipher pre-update snapshot: non-empty, not plaintext
     * SQLite, openable with this install's SQLCipher key, and passing `PRAGMA integrity_check`
     * with a clean schema (F-08).
     */
    fun isFullyVerifiedEncryptedSnapshot(
        file: File,
        key: ByteArray = keyManager.getOrCreatePassphrase()
    ): Boolean =
        file.exists() && file.length() > 0L && !looksLikeSqlite(file) &&
            keyManager.isEncryptedSQLite(file, key) &&
            keyManager.passesIntegrityCheck(file, key)

    /** Verifies either an encrypted SQLCipher pre-update snapshot or a legacy plaintext one. */
    fun isFullyVerifiedPreUpdateSnapshot(file: File): Boolean =
        if (looksLikeSqlite(file)) {
            isFullyVerifiedPlaintextSnapshot(file)
        } else {
            runCatching { isFullyVerifiedEncryptedSnapshot(file) }.getOrDefault(false)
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

    internal fun invalidBackupFailureRes(encrypted: Boolean, prefix: ByteArray): Int =
        if (!encrypted && looksLikeLegacyKeystoreBlob(prefix)) {
            R.string.backup_legacy_device_key
        } else {
            R.string.backup_invalid
        }

    /**
     * Creates a brand-new document in [tree] and writes to it (RV-M4). An existing
     * backup with the same requested name is never opened — SAF providers uniquify
     * the new document's name instead, and the returned [DocumentFile] carries the
     * actual name/uri callers must verify and prune by. On any write failure the
     * just-created partial document is deleted and null is returned.
     */
    private fun createNewDocumentInTree(
        tree: DocumentFile,
        destName: String,
        write: (java.io.OutputStream) -> Unit
    ): DocumentFile? {
        val doc = try {
            tree.createFile("application/octet-stream", destName)
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating $destName in the backup tree (${e.javaClass.simpleName})")
            null
        } ?: run {
            Log.e(TAG, "Could not create $destName in the backup tree")
            return null
        }
        return try {
            val stream = context.contentResolver.openOutputStream(doc.uri, "wt")
            if (stream == null) {
                Log.e(TAG, "Could not open $destName for writing")
                runCatching { doc.delete() }
                null
            } else {
                stream.use(write)
                doc
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed writing to backup tree (${e.javaClass.simpleName})")
            runCatching { doc.delete() }
            null
        }
    }

}
