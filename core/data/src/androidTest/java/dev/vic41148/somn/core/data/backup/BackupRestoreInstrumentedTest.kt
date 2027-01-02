package dev.vic41148.somn.core.data.backup

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.work.WorkManager
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.database.ALL_MIGRATIONS
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.AlarmEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.core.data.database.entity.UserProfileEntity
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * On-device coverage for the backup/restore path. Robolectric does not reproduce real SQLite WAL
 * behaviour or the Android Keystore faithfully enough to trust here, and both are load-bearing:
 * the WAL is why a naive file copy loses the most recent night, and the Keystore is why the old
 * NAS payload could never be restored anywhere.
 *
 * The live database is encrypted exactly like production (SQLCipher + Keystore-wrapped key), so
 * restore paths that branch on ciphertext-vs-plaintext are exercised for real.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val portableCrypto = PortableCrypto()
    private val passphrase = "TEST-PASS-PHRASE-0001"

    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var database: SleepDatabase
    private lateinit var repository: BackupRepository

    /** Records alarm cancellations so the R8 restore test can assert the pre-swap cancel. */
    private class RecordingAlarmScheduler : AlarmScheduler {
        val cancelledIds = mutableListOf<Long>()
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) {
            cancelledIds.add(alarmId)
        }
    }

    private val alarmScheduler = RecordingAlarmScheduler()

    private val markerStart = 1_753_900_000_000L

    @Before
    fun setUp() {
        deleteDatabaseFiles()
        keyManager = DatabaseKeyManager(context, EncryptionUtils())
        database = openDatabase()
        repository = BackupRepository(
            context = context,
            preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils()),
            database = database,
            portableCrypto = portableCrypto,
            keyManager = keyManager,
            alarmScheduler = alarmScheduler
        )
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        deleteDatabaseFiles()
        context.cacheDir.listFiles()?.filter { it.name.startsWith("backup-test") }?.forEach { it.delete() }
    }

    // ---- The filename regression ----

    @Test
    fun databaseFileResolvesToTheFileRoomActuallyWrote() = runBlocking {
        insertMarkerSession()

        // The original defect: backups read getDatabasePath("somn-database"), which never existed,
        // so the exists() guard was always false and the DB was silently skipped every time.
        val resolved = repository.databaseFile()

        assertThat(resolved.name).isEqualTo(SleepDatabase.DATABASE_NAME)
        assertThat(resolved.exists()).isTrue()
        assertThat(resolved.length()).isGreaterThan(0L)
        assertThat(File(context.getDatabasePath("somn-database").path).exists()).isFalse()
    }

    // ---- The write-ahead log ----

    @Test
    fun checkpointMakesRecentWritesVisibleInTheMainDatabaseFile() = runBlocking {
        insertMarkerSession()

        repository.checkpointWal()

        // Read the raw file the way a restore would, not through the live Room handle, which would
        // happily serve rows still sitting in -wal and hide the whole problem.
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    /**
     * P1-1: while a read transaction is held open, the WAL checkpoint reports busy.
     * The encrypted pre-update snapshot must then abort without writing anything
     * (a raw copy would verify as an older state while silently dropping the
     * committed marker frame), and succeed cleanly once the reader lets go.
     */
    @Test
    fun encryptedPreUpdateSnapshotAbortsWhileWalCheckpointIsBusy() = runBlocking {
        insertMarkerSession()
        val dest = File(context.cacheDir, "backup-test-busy-snapshot.db")
        dest.delete()

        // Hold the read transaction on a *separate* connection to the same file:
        // holding it on Room's own pooled connection would starve the snapshot's
        // IO-thread checkpoint of a connection instead of exercising "busy".
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(repository.databaseFile().absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(SleepDatabase.SCHEMA_VERSION) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val holder = SupportOpenHelperFactory(keyManager.getOrCreatePassphrase()).create(config)
        val readerDb = holder.writableDatabase
        readerDb.beginTransactionNonExclusive()
        try {
            readerDb.query("SELECT COUNT(*) FROM sleep_sessions").use { it.moveToFirst() }
            val written = repository.writeEncryptedPreUpdateSnapshot(dest)
            assertThat(written).isFalse()
            assertThat(dest.exists()).isFalse()
        } finally {
            readerDb.endTransaction()
            holder.close()
        }

        assertThat(repository.writeEncryptedPreUpdateSnapshot(dest)).isTrue()
        assertThat(markerRowsIn(dest)).isEqualTo(1)
    }

    // ---- Full round trip ----

    @Test
    fun encryptedBackupRestoresTheDataItCaptured() = runBlocking {
        insertMarkerSession()
        val backup = writeEncryptedBackup()

        // Wipe the live data so a passing assertion can only come from the restored file.
        database.clearAllTables()
        repository.checkpointWal()
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(0)

        val result = repository.restoreDatabase(Uri.fromFile(backup), passphrase)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        // Checked before reading any rows: opening the restored file re-creates -shm, so asserting
        // this after a query would only prove that SQLite works.
        assertThat(File("${repository.databaseFile().path}-wal").exists()).isFalse()
        assertThat(File("${repository.databaseFile().path}-shm").exists()).isFalse()

        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    /**
     * P1-4: with tracking active, restoreDatabase itself refuses before staging
     * anything — Room is never closed under a live writer, whichever entry point
     * (settings, update-restore) initiated the restore.
     */
    @Test
    fun restoreRefusesWhileTrackingIsActiveWithoutTouchingTheDatabase() = runBlocking {
        insertMarkerSession()
        val backup = writeEncryptedBackup()
        val trackingRepository = BackupRepository(
            context = context,
            preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils()),
            database = database,
            portableCrypto = portableCrypto,
            keyManager = keyManager,
            alarmScheduler = alarmScheduler,
            trackingActive = dev.vic41148.somn.core.data.backup.TrackingActivePredicate { true }
        )

        val result = trackingRepository.restoreDatabase(Uri.fromFile(backup), passphrase)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat((result as BackupRepository.RestoreResult.Failure).message)
            .contains("Stop sleep tracking")
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreRejectsTheWrongPassphraseWithoutTouchingTheDatabase() = runBlocking {
        insertMarkerSession()
        val backup = writeEncryptedBackup()

        val result = repository.restoreDatabase(Uri.fromFile(backup), "NOT-THE-PASSPHRASE")

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        // The live database must survive a failed restore intact.
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreRefusesAKeystoreEncryptedPayload() = runBlocking {
        insertMarkerSession()
        repository.checkpointWal()

        // Exactly what the old NasSyncWorker uploaded: a real Keystore-encrypted blob, produced by
        // the real hardware-backed key on this device.
        val legacy = File(context.cacheDir, "backup-test-legacy.enc")
        legacy.writeBytes(EncryptionUtils().encryptBytes(repository.databaseFile().readBytes()))

        val result = repository.restoreDatabase(Uri.fromFile(legacy), passphrase)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        val message = (result as BackupRepository.RestoreResult.Failure).message
        // Must name the real cause. Telling the user to check their recovery key would send them
        // retyping a key that can never work on a device-bound payload.
        assertThat(message).contains("device-bound")
        assertThat(message).doesNotContain("recovery passphrase")
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreRejectsAFileThatDecryptsToSomethingOtherThanADatabase() = runBlocking {
        insertMarkerSession()

        val notADatabase = File(context.cacheDir, "backup-test-junk.enc")
        val kek = portableCrypto.deriveKek(passphrase.toCharArray())
        notADatabase.writeBytes(portableCrypto.encrypt("definitely not SQLite".toByteArray(), kek))

        val result = repository.restoreDatabase(Uri.fromFile(notADatabase), passphrase)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun plaintextBackupsRestoreWithoutAPassphrase() = runBlocking {
        insertMarkerSession()
        repository.checkpointWal()

        // A genuine plaintext backup, as written before a recovery key exists.
        val plain = File(context.cacheDir, "backup-test-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, plain)
        database.clearAllTables()
        repository.checkpointWal()

        val result = repository.restoreDatabase(Uri.fromFile(plain), passphrase = null)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreRejectsAValidDatabaseWithUnknownTablesOrTriggers() = runBlocking {
        insertMarkerSession()
        repository.checkpointWal()

        // Structurally valid SQLite, but not ours: an unknown table plus a trigger, which the
        // schema allowlist must refuse before the live database is touched.
        val foreign = File(context.cacheDir, "backup-test-foreign.db")
        if (foreign.exists()) foreign.delete()
        val raw = SQLiteDatabase.openOrCreateDatabase(foreign.path, null)
        raw.execSQL("CREATE TABLE attacker_table (id INTEGER PRIMARY KEY, payload TEXT)")
        raw.execSQL("INSERT INTO attacker_table VALUES (1, 'x')")
        raw.execSQL(
            "CREATE TRIGGER evil AFTER INSERT ON attacker_table BEGIN SELECT 1; END"
        )
        raw.close()

        val result = repository.restoreDatabase(Uri.fromFile(foreign), passphrase = null)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun encryptedNasSnapshotPayloadIsAPlaintextExport() = runBlocking {
        insertMarkerSession()
        val sqliteHeader = "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte()

        // The live file is SQLCipher ciphertext, not something a fresh install can open.
        repository.checkpointWal()
        assertThat(header(repository.databaseFile())).isNotEqualTo(sqliteHeader)

        val envelope = File(context.cacheDir, "backup-test-nas-snapshot.enc")
        repository.writeEncryptedDatabaseSnapshot(
            envelope,
            portableCrypto.deriveKek(passphrase.toCharArray())
        )

        val payload = File(context.cacheDir, "backup-test-nas-payload.db")
        envelope.inputStream().use { input ->
            payload.outputStream().use { output ->
                portableCrypto.decrypt(input, output, passphrase.toCharArray())
            }
        }

        // The regression: the NAS snapshot must envelope a plaintext export. If it enveloped the
        // live SQLCipher file instead, this header would be a random salt and the restore below
        // would fail on any install holding a different database key.
        assertThat(header(payload)).isEqualTo(sqliteHeader)

        database.clearAllTables()
        repository.checkpointWal()
        val result = repository.restoreDatabase(Uri.fromFile(envelope), passphrase)

        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    // ---- Empty-database guard and key verification (F-R1) ----

    @Test
    fun hasUserDataIsFalseForAnEmptyDatabaseEvenWithAnOnboardingProfileRow() = runBlocking {
        // A fresh install has no history, but onboarding has already written the
        // user_profile row. Counting that row would defeat the empty-database skip
        // and let a fresh install back up over an old folder's history.
        assertThat(repository.hasUserData()).isFalse()

        database.userProfileDao().upsert(UserProfileEntity(onboardingCompleted = true))
        assertThat(repository.hasUserData()).isFalse()

        insertMarkerSession()
        assertThat(repository.hasUserData()).isTrue()
    }

    @Test
    fun verifyPassphraseAgainstBackupAcceptsOnlyTheKeyThatOpensTheBackup() = runBlocking {
        insertMarkerSession()
        val envelope = File(context.cacheDir, "backup-test-verify.enc")
        repository.writeEncryptedDatabaseSnapshot(
            envelope,
            portableCrypto.deriveKek(passphrase.toCharArray())
        )

        // P0-1: verification returns the exact candidate that opened the envelope.
        assertThat(repository.verifyPassphraseAgainstBackup(Uri.fromFile(envelope), passphrase))
            .isEqualTo(passphrase)
        assertThat(
            repository.verifyPassphraseAgainstBackup(Uri.fromFile(envelope), "NOT-THE-PASSPHRASE")
        ).isNull()

        // A plaintext backup cannot verify any key: it was never encrypted with one.
        val plain = File(context.cacheDir, "backup-test-verify-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, plain)
        assertThat(repository.verifyPassphraseAgainstBackup(Uri.fromFile(plain), passphrase)).isNull()
    }

    /**
     * P0-1 regression: restoring with a hand-typed variant (lowercase, dashless,
     * O-for-0/I-for-1, spaced) must resolve to the canonical key, and a backup
     * written under that resolved key must open with the canonical written key —
     * never only with the variant text.
     */
    @Test
    fun variantRestoreResolvesCanonicalKeySoNewBackupsOpenWithIt() = runBlocking {
        insertMarkerSession()
        val canonical = "WVAH-MN52-HDXD-XQ41-6G3R-6015-NTPV-CQEK"
        val variant = canonical.lowercase().replace("-", "")
            .replace("0", "o").replace("1", "i")
            .chunked(4).joinToString(" ") + " "
        val envelope = File(context.cacheDir, "backup-test-variant.enc")
        repository.writeEncryptedDatabaseSnapshot(
            envelope,
            portableCrypto.deriveKek(canonical.toCharArray())
        )

        // Verification against the variant resolves to the canonical form.
        assertThat(repository.verifyPassphraseAgainstBackup(Uri.fromFile(envelope), variant))
            .isEqualTo(canonical)

        // Empty the live DB so the safety copy is skipped, as in the round-trip test.
        database.clearAllTables()
        repository.checkpointWal()

        val result = repository.restoreDatabase(Uri.fromFile(envelope), variant)
        val success = result as BackupRepository.RestoreResult.SuccessRestartRequired
        assertThat(success.resolvedPassphrase).isEqualTo(canonical)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)

        // A backup written under the resolved (adopted) key opens with the canonical key.
        val envelope2 = File(context.cacheDir, "backup-test-variant2.enc")
        repository.writeEncryptedDatabaseSnapshot(
            envelope2,
            portableCrypto.deriveKek(success.resolvedPassphrase!!.toCharArray())
        )
        assertThat(repository.verifyPassphraseAgainstBackup(Uri.fromFile(envelope2), canonical))
            .isEqualTo(canonical)
        // And the variant still resolves to canonical against the new backup.
        assertThat(repository.verifyPassphraseAgainstBackup(Uri.fromFile(envelope2), variant))
            .isEqualTo(canonical)
    }

    // ---- Safety-copy destination and schema version (F-R2, F-R3) ----

    @Test
    fun restoreWithDataAndNoSafetyDestinationChangesNothing() = runBlocking {
        insertMarkerSession()
        repository.checkpointWal()
        val backup = File(context.cacheDir, "backup-test-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, backup)
        clearBackupPreferences()

        val result = repository.restoreDatabase(Uri.fromFile(backup), passphrase = null)

        // No folder and no chosen destination: the live database must be untouched,
        // and the caller is asked to obtain a destination instead of the snapshot
        // silently landing in app-private cache (F-R2).
        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.NeedsSafetyCopyDestination::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreWithAChosenSafetyDestinationSucceedsAndWritesThatFile() = runBlocking {
        insertMarkerSession()
        repository.checkpointWal()
        val backup = File(context.cacheDir, "backup-test-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, backup)
        clearBackupPreferences()
        val destination = File(context.cacheDir, "backup-test-safety-copy.db")
        if (destination.exists()) destination.delete()

        val result = repository.restoreDatabase(
            Uri.fromFile(backup),
            passphrase = null,
            safetyCopyDestinationUri = Uri.fromFile(destination)
        )

        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        assertThat(destination.exists()).isTrue()
        assertThat(destination.length()).isGreaterThan(0L)
        assertThat(header(destination))
            .isEqualTo("SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte())
    }

    @Test
    fun restoreRefusesNewerSchemaVersion() = runBlocking {
        insertMarkerSession()
        val fixture = schemaFixture(
            "backup-test-newer.db",
            version = SleepDatabase.SCHEMA_VERSION + 1,
            withRequiredTables = true
        )

        val result = repository.restoreDatabase(Uri.fromFile(fixture), passphrase = null)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat((result as BackupRepository.RestoreResult.Failure).message)
            .isEqualTo(context.getString(dev.vic41148.somn.core.data.R.string.backup_schema_too_new))
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreRefusesVersionOneAndZeroSchema() = runBlocking {
        insertMarkerSession()

        val v1 = schemaFixture("backup-test-v1.db", version = 1, withRequiredTables = true)
        val v1Result = repository.restoreDatabase(Uri.fromFile(v1), passphrase = null)
        assertThat(v1Result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat((v1Result as BackupRepository.RestoreResult.Failure).message)
            .isEqualTo(context.getString(dev.vic41148.somn.core.data.R.string.backup_schema_too_old))

        val v0 = schemaFixture("backup-test-v0.db", version = 0, withRequiredTables = true)
        val v0Result = repository.restoreDatabase(Uri.fromFile(v0), passphrase = null)
        assertThat(v0Result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun restoreRefusesAZeroTableDatabase() = runBlocking {
        insertMarkerSession()
        val fixture = schemaFixture("backup-test-empty.db", version = 14, withRequiredTables = false)

        val result = repository.restoreDatabase(Uri.fromFile(fixture), passphrase = null)

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun v2SchemaBackupStillRestores() = runBlocking {
        insertMarkerSession()
        val fixture = realV2SchemaFixture("backup-test-v2.db")
        clearBackupPreferences()
        val destination = File(context.cacheDir, "backup-test-safety-v2.db")

        val result = repository.restoreDatabase(
            Uri.fromFile(fixture),
            passphrase = null,
            safetyCopyDestinationUri = Uri.fromFile(destination)
        )

        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)

        // The restarted app opens this file with Room + migrations: it must come up
        // and serve the marker session (RV-M1).
        val reopened = openDatabase()
        try {
            val count = reopened.openHelper.writableDatabase.query(
                "SELECT COUNT(*) FROM sleep_sessions WHERE startTimeMillis = $markerStart"
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
            assertThat(count).isEqualTo(1)
        } finally {
            runCatching { reopened.close() }
        }
        Unit
    }

    @Test
    fun restoreRefusesAFileWhoseTablesHaveTheWrongColumns() = runBlocking {
        // RV-M1: correct table names and version, wrong columns. Name/version
        // checks pass it, but Room would throw on every launch after the swap —
        // the staged copy must be opened with Room (and column-checked) first.
        insertMarkerSession()
        val fixture = schemaFixture("backup-test-wrong-columns.db", version = 14, withRequiredTables = true)
        clearBackupPreferences()
        val destination = File(context.cacheDir, "backup-test-safety-wrong-columns.db")

        val result = repository.restoreDatabase(
            Uri.fromFile(fixture),
            passphrase = null,
            safetyCopyDestinationUri = Uri.fromFile(destination)
        )

        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
        Unit
    }

    @Test
    fun restoreCancelsAlarmsFromTheOldDatabaseBeforeTheSwap() = runBlocking {
        insertMarkerSession()
        val enabledId = database.alarmDao().insert(
            AlarmEntity(hour = 7, minute = 0, label = "enabled", isEnabled = true)
        )
        val disabledId = database.alarmDao().insert(
            AlarmEntity(hour = 8, minute = 30, label = "disabled", isEnabled = false)
        )
        repository.checkpointWal()
        val backup = File(context.cacheDir, "backup-test-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, backup)
        clearBackupPreferences()
        val destination = File(context.cacheDir, "backup-test-safety-r8.db")
        if (destination.exists()) destination.delete()

        val result = repository.restoreDatabase(
            Uri.fromFile(backup),
            passphrase = null,
            safetyCopyDestinationUri = Uri.fromFile(destination)
        )

        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        // PendingIntents for alarms that only exist in the old database would otherwise
        // survive the restart and ring for data that is no longer there (F-R8).
        assertThat(alarmScheduler.cancelledIds)
            .containsExactly(enabledId, disabledId)
        Unit
    }

    @Test
    fun dismissBackupIsEnqueuedAsUniqueWork() {
        // F-S1: the alarm-dismiss backup runs as WorkManager work so the ringing
        // service can stop immediately instead of suspending after leaving the
        // foreground (where a stale stopSelf could kill the next alarm's episode).
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(BackupRepository.DISMISS_BACKUP_WORK_NAME).result.get(15, TimeUnit.SECONDS)

        repository.enqueueDismissBackup()

        val infos = workManager
            .getWorkInfosForUniqueWork(BackupRepository.DISMISS_BACKUP_WORK_NAME)
            .get(15, TimeUnit.SECONDS)
        assertThat(infos).isNotEmpty()
        workManager.cancelUniqueWork(BackupRepository.DISMISS_BACKUP_WORK_NAME).result.get(15, TimeUnit.SECONDS)
    }

    @Test
    fun forcedDatabaseOpenErrorLeavesDatabaseAndKeyUntouched() {
        // F-D1: any open failure used to quarantine the database under an
        // unreachable name and delete the (possibly correct) key, then start
        // over with a fresh empty database. A forced error must leave both
        // the database file and the key file exactly as they were.
        runBlocking {
            insertMarkerSession()
            repository.checkpointWal()
        }
        val originalKey = keyManager.getOrCreatePassphrase()
        val keyFile = File(context.filesDir, "db_key.bin")
        val keyBytesBefore = keyFile.readBytes()
        val dbFile = repository.databaseFile()
        runCatching { database.close() }
        val corrupted = dbFile.readBytes().also { bytes ->
            for (i in 0 until minOf(32, bytes.size)) bytes[i] = 0xFF.toByte()
        }
        dbFile.writeBytes(corrupted)

        val resultKey = keyManager.getOrCreatePassphrase()

        assertThat(resultKey).isEqualTo(originalKey)
        assertThat(keyFile.readBytes()).isEqualTo(keyBytesBefore)
        assertThat(dbFile.readBytes()).isEqualTo(corrupted)
        assertThat(
            dbFile.parentFile?.listFiles()?.any { it.name.contains("unreadable") } == true
        ).isFalse()
    }

    @Test
    fun plaintextDatabaseMigratesToEncryptedWithRowsIntact() {
        // F-D2: the one-time plaintext upgrade must swap the verified encrypted copy
        // in without deleting the plaintext original first, and leave no residue.
        runCatching { database.close() }
        deleteDatabaseFiles()
        File(context.filesDir, "db_key.bin").delete()
        val dbFile = repository.databaseFile()
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile.path, null).use { raw ->
            raw.execSQL(
                "CREATE TABLE sleep_sessions (id INTEGER PRIMARY KEY, startTimeMillis INTEGER)"
            )
            raw.execSQL("INSERT INTO sleep_sessions (startTimeMillis) VALUES ($markerStart)")
            raw.execSQL("PRAGMA user_version = ${SleepDatabase.SCHEMA_VERSION}")
        }

        val key = keyManager.getOrCreatePassphrase()

        assertThat(header(dbFile)).isNotEqualTo(
            "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte()
        )
        assertThat(keyManager.isEncryptedSQLite(dbFile, key)).isTrue()
        assertThat(File("${dbFile.path}.migrating").exists()).isFalse()
        assertThat(markerRowsIn(dbFile)).isEqualTo(1)
    }

    @Test
    fun verifiedSnapshotInstallKeepsPreviousBackupWhenNewOneIsInvalid() {
        // F-U4: a new pre-update backup must be verified before the previous one is
        // replaced — never delete the good backup first and copy afterwards.
        val dir = File(context.cacheDir, "preupdate-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val sqliteHeader = "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte()
        val previous = File(dir, "somn-preupdate-20260101-000000.db")
            .apply { writeBytes(sqliteHeader + byteArrayOf(1, 2, 3)) }
        val invalidSource = File(context.cacheDir, "backup-test-invalid-snapshot.db")
            .apply { writeBytes(ByteArray(0)) }

        var threw = false
        try {
            PreUpdateBackupFiles.installVerifiedSnapshot(
                dir,
                invalidSource,
                "somn-preupdate-20261225-120000.db",
                verify = repository::isFullyVerifiedPlaintextSnapshot
            )
        } catch (e: IOException) {
            threw = true
        }
        assertThat(threw).isTrue()
        assertThat(previous.exists()).isTrue()

        val validSource = File(context.cacheDir, "backup-test-valid-snapshot.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, validSource)
        val installed = PreUpdateBackupFiles.installVerifiedSnapshot(
            dir,
            validSource,
            "somn-preupdate-20261225-120000.db",
            verify = repository::isFullyVerifiedPlaintextSnapshot
        )
        assertThat(installed.exists()).isTrue()
        assertThat(previous.exists()).isFalse()
        dir.deleteRecursively()
    }

    @Test
    fun keepPreUpdateBackupRejectsHeaderValidCorruptSnapshotAndKeepsPrevious() = runBlocking {
        // Q4 follow-up: a snapshot whose SQLite header is intact but whose body is
        // truncated must fail full verification and never prune the previous
        // good snapshot — header-only checking let exactly this file through.
        insertMarkerSession()
        repository.checkpointWal()
        val store = dev.vic41148.somn.core.data.update.UpdateBackupStore(
            context,
            SomnPreferencesRepository(context, EncryptionUtils()),
            repository,
            portableCrypto
        )
        val dir = File(context.filesDir, "update_backups").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val genuine = File(context.cacheDir, "backup-test-genuine-snapshot.db")
            keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, genuine)
            val previousSource = File(context.cacheDir, "somn-preupdate-20260101-000000.db")
            genuine.copyTo(previousSource, overwrite = true)
            store.keepPreUpdateBackup(previousSource)
            assertThat(File(dir, "somn-preupdate-20260101-000000.db").exists()).isTrue()

            val corruptSource = File(context.cacheDir, "somn-preupdate-20261225-120000.db")
            genuine.copyTo(corruptSource, overwrite = true)
            corruptSource.writeBytes(corruptSource.readBytes().copyOf(100))

            var threw = false
            try {
                store.keepPreUpdateBackup(corruptSource)
            } catch (e: IOException) {
                threw = true
            }
            assertThat(threw).isTrue()
            assertThat(File(dir, "somn-preupdate-20260101-000000.db").exists()).isTrue()
            assertThat(File(dir, "somn-preupdate-20261225-120000.db").exists()).isFalse()
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }

    @Test
    fun updateFlowCreateBackup_storesEncryptedSnapshotRemovesCacheStagingAndRestores() = runBlocking {
        // F-08: UpdateFlow.createBackup must never leave plaintext DB copies in cacheDir/pre_update
        // or filesDir/update_backups; the verified backup in filesDir/update_backups must be
        // encrypted at rest (SQLCipher) and restorable without a recovery passphrase.
        insertMarkerSession()
        repository.checkpointWal()
        val prefs = SomnPreferencesRepository(context, EncryptionUtils())
        val store = dev.vic41148.somn.core.data.update.UpdateBackupStore(
            context, prefs, repository, portableCrypto
        )
        val flow = dev.vic41148.somn.core.data.update.UpdateFlow(
            context,
            dev.vic41148.somn.core.data.update.UpdateRepository(context),
            store,
            repository,
            prefs
        )
        val cacheDir = File(context.cacheDir, "pre_update").apply { deleteRecursively() }
        val backupDir = File(context.filesDir, "update_backups").apply { deleteRecursively() }
        try {
            val result = flow.createBackup()
            assertThat(result.isSuccess).isTrue()
            val name = result.getOrThrow()
            assertThat(name).isNotEmpty()

            // Temporary staging file in cacheDir/pre_update/ must be removed.
            assertThat(cacheDir.listFiles()?.toList().orEmpty()).isEmpty()

            // Verified backup in filesDir/update_backups/ must exist and be encrypted (not plaintext SQLite).
            val saved = File(backupDir, name)
            assertThat(saved.exists()).isTrue()
            val sqliteHeader = "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte()
            assertThat(header(saved)).isNotEqualTo(sqliteHeader)

            // And it must restore cleanly without needing a recovery passphrase.
            database.clearAllTables()
            repository.checkpointWal()
            assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(0)

            val restored = repository.restoreDatabase(Uri.fromFile(saved), passphrase = null)
            assertThat(restored)
                .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
            assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
        } finally {
            cacheDir.deleteRecursively()
            backupDir.deleteRecursively()
        }
        Unit
    }

    @Test
    fun preUpdateSnapshotRestoresTheSameSessions() = runBlocking {
        insertMarkerSession()
        repository.checkpointWal()
        val dest = File(context.cacheDir, "backup-test-preupdate.db")
        if (dest.exists()) dest.delete()

        assertThat(repository.writePreUpdateSnapshot(dest)).isTrue()
        assertThat(header(dest))
            .isEqualTo("SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte())

        database.clearAllTables()
        repository.checkpointWal()
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(0)

        val result = repository.restoreDatabase(Uri.fromFile(dest), passphrase = null)

        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(1)
    }

    @Test
    fun snapshotExportWorksAfterARestoreBuiltTheLiveDatabase() = runBlocking {
        // Regression: after a restore, the live DB was built by importPlaintextCopy,
        // whose schema includes framework system tables. Exporting it again for the
        // next backup must not fail replaying them into the new export file.
        insertMarkerSession()
        repository.checkpointWal()
        val plain = File(context.cacheDir, "backup-test-restore-then-export.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, plain)
        database.clearAllTables()
        repository.checkpointWal()

        val restored = repository.restoreDatabase(Uri.fromFile(plain), passphrase = null)
        assertThat(restored)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)

        // Reopen like the restarted app would, then export again.
        val reopened = openDatabase()
        try {
            val second = BackupRepository(
                context,
                SomnPreferencesRepository(context, EncryptionUtils()),
                reopened,
                portableCrypto,
                keyManager,
                alarmScheduler
            )
            val dest2 = File(context.cacheDir, "backup-test-after-restore-snapshot.db")
            if (dest2.exists()) dest2.delete()
            File("${dest2.path}.writing").delete()
            assertThat(second.writePreUpdateSnapshot(dest2)).isTrue()
            assertThat(header(dest2))
                .isEqualTo("SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte())
        } finally {
            runCatching { reopened.close() }
        }
        Unit
    }

    @Test
    fun preUpdateSnapshotWritesNothingForAnEmptyDatabase() = runBlocking {
        val dest = File(context.cacheDir, "backup-test-preupdate-empty.db")
        if (dest.exists()) dest.delete()

        assertThat(repository.writePreUpdateSnapshot(dest)).isFalse()
        assertThat(dest.exists()).isFalse()
    }

    @Test
    fun wipeDeleteAllDataOnMainThreadClearsTables() = runBlocking(Dispatchers.Main) {
        // F-X1: the settings wipe runs on the main dispatcher. Room's clearAllTables
        // asserts not-main-thread, so the old order (clip files first, tables second)
        // deleted every recording and then deterministically threw, leaving all rows
        // in place. deleteAllData must hop off the main thread itself.
        insertMarkerSession()
        val sleepRepository = SleepRepository(
            database,
            database.sleepSessionDao(),
            database.sleepEpochDao(),
            database.audioEventDao(),
            database.externalVitalsDao()
        )

        sleepRepository.deleteAllData()

        assertThat(markerRowsIn(repository.databaseFile())).isEqualTo(0)
    }

    @Test
    fun wipeSweepDeletesAppStorageBackupCopiesAndClips() = runBlocking {
        // F-X4: after a wipe, no backup copies may remain in app storage — the
        // pre-update snapshot dir, its cache staging dir, restore staging temps,
        // materialized visible copies, and clip files (referenced or orphaned).
        val updateDir = File(context.filesDir, "update_backups").apply { mkdirs() }
        val oldZip = File(updateDir, "somn-export-test.zip").apply { writeText("x") }
        val preUpdateCache = File(context.cacheDir, "pre_update").apply { mkdirs() }
        val snap = File(preUpdateCache, "somn-preupdate-test.db").apply { writeText("x") }
        val staging = File(context.cacheDir, "restore-123.db").apply { writeText("x") }
        val materialized = File(context.cacheDir, "somn-preupdate-20261225-120000.db.enc")
            .apply { writeText("x") }
        val keep = File(context.cacheDir, "keep-me.txt").apply { writeText("keep") }
        val clipDir = File(context.filesDir, "sleep_talk").apply { mkdirs() }
        val clip = File(clipDir, "clip.wav").apply { writeText("wav") }

        repository.deleteAppStorageBackupCopies()

        assertThat(oldZip.exists()).isFalse()
        assertThat(snap.exists()).isFalse()
        assertThat(staging.exists()).isFalse()
        assertThat(materialized.exists()).isFalse()
        assertThat(clip.exists()).isFalse()
        assertThat(keep.exists()).isTrue()
        keep.delete()
        Unit
    }

    @Test
    fun legacyBackupFilesUntouchedByEmptyBackupAndNeverPruned() = runBlocking {
        // F-R1 done-when, end to end through performSilentBackup against a fake SAF
        // tree: with legacy sleep_tracker.db[.enc] in the chosen folder, an empty
        // database writes nothing, and with one night recorded the backup writes only
        // a new install-stamped dated file. Legacy files stay byte-identical both times.
        val folder = File(context.cacheDir, "r1-legacy-folder").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            val legacyPlain = File(folder, "sleep_tracker.db")
                .apply { writeBytes(byteArrayOf(10, 20, 30, 40)) }
            val legacyEnc = File(folder, "sleep_tracker.db.enc")
                .apply { writeBytes(byteArrayOf(50, 60, 70, 80, 90)) }
            clearBackupPreferences()
            val prefs = SomnPreferencesRepository(context, EncryptionUtils())
            prefs.updateBackupUri(grantFakeTree(folder).toString())

            // Empty database: the silent backup writes nothing at all.
            val emptyResult = repository.performSilentBackup()
            assertThat(emptyResult)
                .isInstanceOf(BackupRepository.BackupResult.SkippedEmpty::class.java)
            assertThat(legacyPlain.readBytes()).isEqualTo(byteArrayOf(10, 20, 30, 40))
            assertThat(legacyEnc.readBytes()).isEqualTo(byteArrayOf(50, 60, 70, 80, 90))
            assertThat(folder.listFiles()?.map { it.name }?.sorted())
                .containsExactly("sleep_tracker.db", "sleep_tracker.db.enc")

            // One night recorded: a real backup runs into the same folder.
            insertMarkerSession()
            val dataResult = repository.performSilentBackup()
            assertThat(dataResult)
                .isInstanceOf(BackupRepository.BackupResult.Success::class.java)
            assertThat(legacyPlain.readBytes()).isEqualTo(byteArrayOf(10, 20, 30, 40))
            assertThat(legacyEnc.readBytes()).isEqualTo(byteArrayOf(50, 60, 70, 80, 90))
            val dated = folder.listFiles()
                ?.firstOrNull { it.name.startsWith("somn-backup-") && it.name.endsWith(".db") }
            assertThat(dated).isNotNull()
            assertThat(header(dated!!))
                .isEqualTo("SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte())
            val installId = prefs.getOrCreateBackupInstallId()
            val names = folder.listFiles()?.map { it.name } ?: emptyList()
            assertThat(
                BackupNaming.selectPrunable(names, installId, java.time.LocalDate.now())
            ).isEmpty()
        } finally {
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun failedBackupWriteKeepsPreviousGoodFile() = runBlocking {
        // F-B3: a failed backup write must not corrupt the previous good backup —
        // backups write new dated files instead of overwriting in place.
        val folder = File(context.cacheDir, "b3-fake-saf").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            clearBackupPreferences()
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupUri(grantFakeTree(folder).toString())
            insertMarkerSession()
            val first = repository.performSilentBackup()
            assertThat(first).isInstanceOf(BackupRepository.BackupResult.Success::class.java)
            val good = folder.listFiles().orEmpty()
                .first { it.name.startsWith("somn-backup-") && it.name.endsWith(".db") }
            val goodBytes = good.readBytes()

            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = markerStart + 1000L,
                    endTimeMillis = markerStart + 1000L + 28_800_000L,
                    sleepDurationMinutes = 465,
                    isCompleted = true
                )
            )
            FakeDocumentsProvider.failWrites.set(true)
            val failed = repository.performSilentBackup()

            assertThat(failed).isInstanceOf(BackupRepository.BackupResult.Failure::class.java)
            assertThat(good.readBytes()).isEqualTo(goodBytes)
        } finally {
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun backupWriteErrorReturnsFailureInsteadOfThrowing() = runBlocking {
        // F-B8: an error thrown inside the backup write comes back as Failure;
        // performSilentBackup must never throw into its callers (alarm dismiss).
        val folder = File(context.cacheDir, "b8-fake-saf").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            clearBackupPreferences()
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupUri(grantFakeTree(folder).toString())
            insertMarkerSession()
            FakeDocumentsProvider.failWrites.set(true)

            val result = repository.performSilentBackup()

            assertThat(result).isInstanceOf(BackupRepository.BackupResult.Failure::class.java)
        } finally {
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun silentlyShortWrittenBackupFailsAndDoesNotPruneTheGoodOne() = runBlocking {
        // RV-M4: a provider that silently short-writes must be caught by full-content
        // verification — today only the header is checked, so the truncated file is
        // reported successful and pruning then deletes the previous good backup.
        val folder = File(context.cacheDir, "b3-shortwrite-saf").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            clearBackupPreferences()
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupUri(grantFakeTree(folder).toString())
            insertMarkerSession()
            assertThat(repository.performSilentBackup())
                .isInstanceOf(BackupRepository.BackupResult.Success::class.java)
            val good = folder.listFiles().orEmpty()
                .first { it.name.startsWith("somn-backup-") && it.name.endsWith(".db") }
            val goodBytes = good.readBytes()

            // Ensure the next backup gets a strictly later name timestamp.
            Thread.sleep(1100)
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = markerStart + 1000L,
                    endTimeMillis = markerStart + 1000L + 28_800_000L,
                    sleepDurationMinutes = 465,
                    isCompleted = true
                )
            )
            FakeDocumentsProvider.truncateWritesAfterBytes.set(1024)
            val failed = repository.performSilentBackup()

            assertThat(failed)
                .isInstanceOf(BackupRepository.BackupResult.Failure::class.java)
            assertThat(good.exists()).isTrue()
            assertThat(good.readBytes()).isEqualTo(goodBytes)
        } finally {
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun legacyPrefsBackupFileIsNeverOpenedForWriting() = runBlocking {
        // RV-M4/N3: the fixed-name prefs copy used to be opened "wt" on every backup.
        // It must stay byte-identical; new prefs copies get their own dated names.
        val folder = File(context.cacheDir, "b3-prefs-saf").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            val legacyPrefs = File(folder, "somn_prefs.preferences_pb")
                .apply { writeBytes(byteArrayOf(7, 7, 7, 7)) }
            clearBackupPreferences()
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupUri(grantFakeTree(folder).toString())
            insertMarkerSession()

            assertThat(repository.performSilentBackup())
                .isInstanceOf(BackupRepository.BackupResult.Success::class.java)
            assertThat(legacyPrefs.readBytes()).isEqualTo(byteArrayOf(7, 7, 7, 7))
        } finally {
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun restoreWaitsForTheBackupLock() = runBlocking {
        // Restore takes the backup lock for its whole swap (RV-M4 follow-up): while
        // a backup holds it, restore must not stage, snapshot or swap anything.
        insertMarkerSession()
        repository.checkpointWal()
        val backup = File(context.cacheDir, "backup-test-lock-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, backup)
        clearBackupPreferences()
        val destination = File(context.cacheDir, "backup-test-lock-safety.db")
        if (destination.exists()) destination.delete()

        val holder = async(Dispatchers.IO) {
            repository.withBackupLock { delay(10_000) }
        }
        delay(300)
        val restoreResult = async(Dispatchers.IO) {
            repository.restoreDatabase(
                Uri.fromFile(backup),
                passphrase = null,
                safetyCopyDestinationUri = Uri.fromFile(destination)
            )
        }

        delay(1_500)
        assertThat(restoreResult.isActive).isTrue()
        assertThat(destination.exists()).isFalse()

        holder.cancelAndJoin()
        assertThat(restoreResult.await())
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        assertThat(destination.exists()).isTrue()
        Unit
    }

    @Test
    fun preUpdateSnapshotWaitsForTheBackupLock() = runBlocking {
        // Q3 follow-up: the pre-update snapshot exports the live database, so it
        // takes the backup lock like every other export — while a backup holds
        // it, the snapshot must not checkpoint or reopen the database.
        insertMarkerSession()
        val holder = async(Dispatchers.IO) {
            repository.withBackupLock { delay(10_000) }
        }
        delay(300)
        val dest = File(context.cacheDir, "backup-test-lock-preupdate.db")
        if (dest.exists()) dest.delete()
        val snapshot = async(Dispatchers.IO) {
            repository.writePreUpdateSnapshot(dest)
        }

        delay(1_500)
        assertThat(snapshot.isActive).isTrue()
        assertThat(dest.exists()).isFalse()

        holder.cancelAndJoin()
        assertThat(snapshot.await()).isTrue()
        assertThat(dest.exists()).isTrue()
        Unit
    }

    @Test
    fun encryptedSnapshotWaitsForTheBackupLock() = runBlocking {
        // Q3 follow-up: the encrypted (NAS/mirror) snapshot also exports the live
        // database and must wait for the backup lock instead of running under a
        // concurrent restore/wipe.
        insertMarkerSession()
        val holder = async(Dispatchers.IO) {
            repository.withBackupLock { delay(10_000) }
        }
        delay(300)
        val dest = File(context.cacheDir, "backup-test-lock-encrypted.enc")
        if (dest.exists()) dest.delete()
        val snapshot = async(Dispatchers.IO) {
            repository.writeEncryptedDatabaseSnapshot(
                dest,
                portableCrypto.deriveKek(passphrase.toCharArray())
            )
        }

        delay(1_500)
        assertThat(snapshot.isActive).isTrue()
        assertThat(dest.exists()).isFalse()

        holder.cancelAndJoin()
        snapshot.await()
        assertThat(dest.exists()).isTrue()
        Unit
    }

    @Test
    fun concurrentBackupsAreSerialised() = runBlocking {
        // F-B3: overlapping backup calls must not write at the same time. The fake
        // provider delays every write open and records the peak number of writers.
        val folder = File(context.cacheDir, "b3-concurrent-saf").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            clearBackupPreferences()
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupUri(grantFakeTree(folder).toString())
            insertMarkerSession()
            FakeDocumentsProvider.slowWrites.set(true)

            val results = kotlinx.coroutines.coroutineScope {
                (1..2).map {
                    async(Dispatchers.IO) { repository.performSilentBackup() }
                }.map { it.await() }
            }

            assertThat(results.all { it is BackupRepository.BackupResult.Success }).isTrue()
            assertThat(FakeDocumentsProvider.maxConcurrentWriters.get()).isEqualTo(1)
            val dated = folder.listFiles()
                ?.filter { it.name.startsWith("somn-backup-") && it.name.endsWith(".db") }
                ?: emptyList()
            assertThat(dated).isNotEmpty()
            dated.forEach { file ->
                assertThat(header(file))
                    .isEqualTo("SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte())
            }
        } finally {
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun wipeCancelsEveryStoredAlarm() = runBlocking {
        // F-X5: a full wipe must cancel every alarm the current database has armed,
        // while the rows (and therefore the ids) still exist.
        val enabledId = database.alarmDao().insert(
            AlarmEntity(hour = 7, minute = 0, label = "enabled", isEnabled = true)
        )
        val disabledId = database.alarmDao().insert(
            AlarmEntity(hour = 8, minute = 30, label = "disabled", isEnabled = false)
        )
        val sleepRepository = SleepRepository(
            database,
            database.sleepSessionDao(),
            database.sleepEpochDao(),
            database.audioEventDao(),
            database.externalVitalsDao()
        )

        sleepRepository.cancelAllAlarms(alarmScheduler)

        assertThat(alarmScheduler.cancelledIds)
            .containsExactly(enabledId, disabledId)
        Unit
    }

    @Test
    fun migrationSwapReportsFailureAndKeepsOriginalWhenRenameCannotReplaceTarget() {
        // F-D2: when the verified copy cannot be renamed over the target (here the
        // target path is a non-empty directory, so rename must fail), the swap must
        // report failure, leave the original untouched, and remove the tmp copy —
        // never report success while nothing was swapped.
        val dir = File(context.cacheDir, "migration-swap-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val target = File(dir, "sleep_tracker.db").apply {
            mkdirs()
            File(this, "child").writeText("original")
        }
        val tmp = File(dir, "sleep_tracker.db.migrating")
            .apply { writeBytes(byteArrayOf(1, 2, 3)) }

        var failure: IllegalStateException? = null
        try {
            keyManager.installMigrationCopy(tmp, target)
        } catch (e: IllegalStateException) {
            failure = e
        }

        assertThat(failure).isNotNull()
        assertThat(File(target, "child").exists()).isTrue()
        assertThat(tmp.exists()).isFalse()
        dir.deleteRecursively()
    }

    @Test
    fun migrationSwapKeepsOriginalBytesWhenRenameFails() {
        // F-D2 proper: with a real file as target and the rename operation forced to
        // fail, the swap must leave the original bytes intact. Delete-first semantics
        // lose the original here even though the failure is reported.
        val dir = File(context.cacheDir, "migration-swap-fail-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val originalBytes = byteArrayOf(9, 8, 7, 6, 5)
        val target = File(dir, "sleep_tracker.db").apply { writeBytes(originalBytes) }
        val tmp = File(dir, "sleep_tracker.db.migrating")
            .apply { writeBytes(byteArrayOf(1, 2, 3)) }

        var failure: IllegalStateException? = null
        try {
            keyManager.installMigrationCopy(tmp, target) { _, _ -> false }
        } catch (e: IllegalStateException) {
            failure = e
        }

        assertThat(failure).isNotNull()
        assertThat(target.exists()).isTrue()
        assertThat(target.readBytes()).isEqualTo(originalBytes)
        assertThat(tmp.exists()).isFalse()
        dir.deleteRecursively()
    }

    /** Points the backup preference at the fake SAF tree and grants it to this package. */
    private fun grantFakeTree(folder: File): Uri {
        val treeUri = FakeDocumentsProvider.treeUriFor(folder)
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, FakeDocumentsProvider.ROOT_DOC_ID
        )
        context.grantUriPermission(
            context.packageName,
            docUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        )
        return treeUri
    }


    @Test
    fun preUpdateFinderPrefersSnapshotsOverLegacyZips() = runBlocking {
        // F-U5: the finder must offer the newest database snapshot, never a legacy
        // export zip, even when the zip file is newer on disk.
        val store = dev.vic41148.somn.core.data.update.UpdateBackupStore(
            context,
            SomnPreferencesRepository(context, EncryptionUtils()),
            repository,
            portableCrypto
        )
        val dir = File(context.filesDir, "update_backups").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val snapshot = File(dir, "somn-preupdate-20261224-080000.db")
                .apply { writeBytes(byteArrayOf(1)) }
            val zip = File(dir, "somn-export-20261225-120000.zip")
                .apply { writeBytes(byteArrayOf(2)) }
            val now = System.currentTimeMillis()
            snapshot.setLastModified(now - 100_000L)
            zip.setLastModified(now)

            val found = store.findLatestPreUpdateBackup()

            assertThat(found?.name).isEqualTo("somn-preupdate-20261224-080000.db")
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }

    @Test
    fun encryptedMirrorIsFindableAfterPrivateCopyIsGone() = runBlocking {
        // F-U5: with a recovery key set, the pre-update flow mirrors an encrypted
        // snapshot to visible storage; after a reinstall (private dir gone, prefs
        // cleared) the finder still locates it by materializing into cache.
        val store = dev.vic41148.somn.core.data.update.UpdateBackupStore(
            context,
            SomnPreferencesRepository(context, EncryptionUtils()),
            repository,
            portableCrypto
        )
        val prefs = SomnPreferencesRepository(context, EncryptionUtils())
        clearBackupPreferences()
        insertMarkerSession()
        repository.checkpointWal()
        prefs.updateBackupPassphrase(passphrase)
        val privateDir = File(context.filesDir, "update_backups").apply {
            deleteRecursively()
            mkdirs()
        }
        var mirroredName: String? = null
        try {
            assertThat(store.mirrorEncryptedSnapshot()).isTrue()

            // Simulate reinstall: private copies and stored prefs are gone.
            privateDir.deleteRecursively()
            prefs.clearAll()

            val found = store.findLatestPreUpdateBackup()
            assertThat(found).isNotNull()
            mirroredName = found!!.name
            assertThat(found.name.startsWith("somn-preupdate-")).isTrue()
            assertThat(found.name.endsWith(".db.enc")).isTrue()
            assertThat(found.file.exists()).isTrue()
            assertThat(found.file.length()).isGreaterThan(0L)
        } finally {
            privateDir.deleteRecursively()
            mirroredName?.let { name ->
                runCatching {
                    val uri = android.provider.MediaStore.Downloads.getContentUri(
                        android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
                    )
                    context.contentResolver.delete(
                        uri,
                        "${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?",
                        arrayOf(name)
                    )
                }
            }
        }
        Unit
    }

    @Test
    fun legacyExportZipIsNotOfferedAsRestorable() = runBlocking {
        // RV-M3: the prompt restores through restoreDatabase, which cannot read the
        // old sessions-only ZIP export. Offering it strands the user in an
        // offer→fail loop, so the finder must ignore legacy zips entirely (and
        // never delete them: a failed/unoffered restore keeps the user's file).
        val store = dev.vic41148.somn.core.data.update.UpdateBackupStore(
            context,
            SomnPreferencesRepository(context, EncryptionUtils()),
            repository,
            portableCrypto
        )
        val privateDir = File(context.filesDir, "update_backups").apply {
            deleteRecursively()
            mkdirs()
        }
        val zipName = "somn-export-20260101-000000.zip"
        val uri = android.provider.MediaStore.Downloads.getContentUri(
            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
        )
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, zipName)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Somn/")
            put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
        }
        val itemUri = context.contentResolver.insert(uri, values)!!
        try {
            context.contentResolver.openOutputStream(itemUri)!!.use { out ->
                out.write(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3))
            }
            val done = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
            }
            context.contentResolver.update(itemUri, done, null, null)

            assertThat(store.findLatestPreUpdateBackup()).isNull()
            // The user's zip file itself is untouched.
            val stillThere = context.contentResolver.query(
                uri,
                arrayOf(android.provider.MediaStore.Downloads.DISPLAY_NAME),
                "${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf(zipName),
                null
            )?.use { it.count > 0 } == true
            assertThat(stillThere).isTrue()
        } finally {
            context.contentResolver.delete(itemUri, null, null)
            privateDir.deleteRecursively()
        }
        Unit
    }

    /**
     * A genuine schema-v2 database: DDL and identity hash copied from the exported
     * schema JSON (`core/data/schemas/.../2.json`), plus one marker session row.
     * (The id-only-table fixture this replaces passed the name checks while being
     * a file Room could never open — see RV-M1.)
     */
    private fun realV2SchemaFixture(name: String): File {
        val fixture = File(context.cacheDir, name)
        if (fixture.exists()) fixture.delete()
        val raw = SQLiteDatabase.openOrCreateDatabase(fixture.path, null)
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `sleep_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`startTimeMillis` INTEGER NOT NULL, `endTimeMillis` INTEGER NOT NULL, " +
                "`sleepDurationMinutes` INTEGER NOT NULL, `timeInBedMinutes` INTEGER NOT NULL, " +
                "`sleepEfficiency` REAL NOT NULL, `sleepOnsetMinutes` INTEGER NOT NULL, " +
                "`wakeEvents` INTEGER NOT NULL, `deepSleepPercent` REAL NOT NULL, " +
                "`lightSleepPercent` REAL NOT NULL, `remSleepPercent` REAL NOT NULL, " +
                "`sleepScore` INTEGER NOT NULL, `moodRating` INTEGER NOT NULL, " +
                "`notes` TEXT NOT NULL, `isCompleted` INTEGER NOT NULL)"
        )
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `sleep_epochs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`sessionId` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL, `stage` TEXT NOT NULL, " +
                "`movementMagnitude` REAL NOT NULL, `movementVariability` REAL NOT NULL, " +
                "FOREIGN KEY(`sessionId`) REFERENCES `sleep_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        raw.execSQL("CREATE INDEX IF NOT EXISTS `index_sleep_epochs_sessionId` ON `sleep_epochs` (`sessionId`)")
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `alarms` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`hour` INTEGER NOT NULL, `minute` INTEGER NOT NULL, `label` TEXT NOT NULL, " +
                "`isEnabled` INTEGER NOT NULL, `repeatDays` TEXT NOT NULL, `wakeWindowMinutes` INTEGER NOT NULL, " +
                "`snoozeDurationMinutes` INTEGER NOT NULL, `maxSnoozeCount` INTEGER NOT NULL, " +
                "`soundUri` TEXT NOT NULL, `vibrationEnabled` INTEGER NOT NULL, " +
                "`gradualVolumeSeconds` INTEGER NOT NULL, `captchaType` TEXT NOT NULL)"
        )
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `tags` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `category` TEXT NOT NULL, `color` INTEGER NOT NULL, " +
                "`icon` TEXT NOT NULL, `isArchived` INTEGER NOT NULL)"
        )
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `session_tags` (`sessionId` INTEGER NOT NULL, `tagId` INTEGER NOT NULL, " +
                "PRIMARY KEY(`sessionId`, `tagId`), " +
                "FOREIGN KEY(`sessionId`) REFERENCES `sleep_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`tagId`) REFERENCES `tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        raw.execSQL("CREATE INDEX IF NOT EXISTS `index_session_tags_sessionId` ON `session_tags` (`sessionId`)")
        raw.execSQL("CREATE INDEX IF NOT EXISTS `index_session_tags_tagId` ON `session_tags` (`tagId`)")
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `user_profile` (`id` INTEGER NOT NULL, `dateOfBirth` TEXT, " +
                "`biologicalSex` TEXT NOT NULL, `lifeStage` TEXT NOT NULL, `chronotype` TEXT NOT NULL, " +
                "`chronotypeMeqScore` INTEGER, `adhdMode` INTEGER NOT NULL, `asdMode` INTEGER NOT NULL, " +
                "`medicationTracking` INTEGER NOT NULL, `targetSleepHours` REAL NOT NULL, " +
                "`pregnancyTrimester` INTEGER, `pregnancyDueDate` TEXT, `cycleLength` INTEGER NOT NULL, " +
                "`lastPeriodStartDate` TEXT, `timezoneId` TEXT NOT NULL, `onboardingCompleted` INTEGER NOT NULL, " +
                "`shiftWorker` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        raw.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        raw.execSQL(
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '9e3e3204d6e3fbabaa95b94f68e59298')"
        )
        raw.execSQL(
            "INSERT INTO sleep_sessions (id, startTimeMillis, endTimeMillis, sleepDurationMinutes, " +
                "timeInBedMinutes, sleepEfficiency, sleepOnsetMinutes, wakeEvents, deepSleepPercent, " +
                "lightSleepPercent, remSleepPercent, sleepScore, moodRating, notes, isCompleted) VALUES " +
                "(42, $markerStart, ${markerStart + 28_800_000L}, 465, 480, 97.0, 0, 0, 20.0, 50.0, 25.0, 80, 0, '', 1)"
        )
        raw.execSQL("PRAGMA user_version = 2")
        raw.close()
        return fixture
    }

    @Test
    fun wipeSweepDeletesTheDownloadsMirrorSomnWrote() = runBlocking {
        // RV-M2 (X4): the encrypted visible mirror is auto-offered back by the
        // update prompt, so a wipe that leaves it behind resurrects deleted data.
        // The sweep must delete mirror files Somn wrote (somn-preupdate-*) while
        // leaving the user's chosen folder and NAS alone.
        val store = dev.vic41148.somn.core.data.update.UpdateBackupStore(
            context,
            SomnPreferencesRepository(context, EncryptionUtils()),
            repository,
            portableCrypto
        )
        val prefs = SomnPreferencesRepository(context, EncryptionUtils())
        clearBackupPreferences()
        insertMarkerSession()
        repository.checkpointWal()
        prefs.updateBackupPassphrase(passphrase)
        File(context.filesDir, "update_backups").deleteRecursively()

        var mirroredName: String? = null
        try {
            assertThat(store.mirrorEncryptedSnapshot()).isTrue()
            mirroredName = store.findLatestPreUpdateBackup()?.name
            assertThat(mirroredName).isNotNull()
            assertThat(mirroredName!!.startsWith("somn-preupdate-")).isTrue()

            repository.deleteAppStorageBackupCopies()

            val uri = android.provider.MediaStore.Downloads.getContentUri(
                android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
            )
            val remaining = context.contentResolver.query(
                uri,
                arrayOf(android.provider.MediaStore.Downloads.DISPLAY_NAME),
                "${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf(mirroredName),
                null
            )?.use { it.count } ?: -1
            assertThat(remaining).isEqualTo(0)
        } finally {
            val uri = android.provider.MediaStore.Downloads.getContentUri(
                android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
            )
            runCatching {
                context.contentResolver.delete(
                    uri,
                    "${android.provider.MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                    arrayOf("somn-preupdate-%")
                )
            }
        }
        Unit
    }

    @Test
    fun safetyCopyUsesTheEnteredRestorePassphrase() = runBlocking {
        // The safety copy protects the data being replaced by THIS restore, so it
        // must be openable with the passphrase just entered for it — not with a
        // different stored key the user may not even hold anymore.
        insertMarkerSession()
        repository.checkpointWal()
        val backup = File(context.cacheDir, "backup-test-plain.db")
        keyManager.exportDecryptedCopy(database.openHelper.writableDatabase, backup)
        clearBackupPreferences()
        runBlocking {
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupPassphrase("STORED-KEY-0001")
        }
        val destination = File(context.cacheDir, "backup-test-safety-entered.db.enc")
        if (destination.exists()) destination.delete()

        val result = repository.restoreDatabase(
            Uri.fromFile(backup),
            passphrase = "ENTERED-KEY-0002",
            safetyCopyDestinationUri = Uri.fromFile(destination)
        )

        assertThat(result)
            .isInstanceOf(BackupRepository.RestoreResult.SuccessRestartRequired::class.java)
        val decrypted = File(context.cacheDir, "backup-test-safety-entered-plain.db")
        destination.inputStream().use { input ->
            decrypted.outputStream().use { output ->
                portableCrypto.decrypt(input, output, "ENTERED-KEY-0002".toCharArray())
            }
        }
        assertThat(header(decrypted))
            .isEqualTo("SQLite format 3".toByteArray(Charsets.US_ASCII) + 0x00.toByte())
        decrypted.delete()
        Unit
    }

    @Test
    fun failedUserDataProbeIsAFailureNotNoData() = runBlocking {
        // Dropping a probed table forces the per-table probe to throw. That must
        // surface as a failure — reporting "no data" would silently skip the
        // backup (and the worker would call it success).
        database.openHelper.writableDatabase.execSQL("DROP TABLE tags")

        org.junit.Assert.assertThrows(Exception::class.java) {
            runBlocking { repository.hasUserData() }
        }
        val result = repository.performSilentBackup()
        assertThat(result)
            .isInstanceOf(BackupRepository.BackupResult.Failure::class.java)
        Unit
    }

    @Test
    fun backupExportFailureReturnsFailureInsteadOfThrowing() = runBlocking {
        // B8 on the export path (RV-M6): with cacheDir gone, creating the plaintext
        // export temp file throws BEFORE any document write — the provider-failure
        // test above cannot reach this, because writeToDocumentTree catches its own
        // errors. performSilentBackup must convert it to Failure, never throw into
        // the alarm-dismiss caller.
        val folder = File(context.filesDir, "b8-export-fake-saf").apply {
            deleteRecursively()
            mkdirs()
        }
        FakeDocumentsProvider.reset()
        try {
            clearBackupPreferences()
            SomnPreferencesRepository(context, EncryptionUtils())
                .updateBackupUri(grantFakeTree(folder).toString())
            insertMarkerSession()
            // A missing cacheDir is silently recreated by createTempFile; making it
            // read-only makes temp creation throw IOException instead.
            android.system.Os.chmod(context.cacheDir.absolutePath, 0x124)

            val result = repository.performSilentBackup()
            assertThat(result)
                .isInstanceOf(BackupRepository.BackupResult.Failure::class.java)
        } finally {
            android.system.Os.chmod(context.cacheDir.absolutePath, 0x1ED)
            context.cacheDir.mkdirs()
            FakeDocumentsProvider.reset()
            folder.deleteRecursively()
        }
        Unit
    }

    private fun schemaFixture(name: String, version: Int, withRequiredTables: Boolean): File {
        val fixture = File(context.cacheDir, name)
        if (fixture.exists()) fixture.delete()
        val raw = SQLiteDatabase.openOrCreateDatabase(fixture.path, null)
        if (withRequiredTables) {
            RestoreSchemaValidator.REQUIRED_TABLES.forEach { table ->
                raw.execSQL("CREATE TABLE \"$table\" (id INTEGER PRIMARY KEY)")
            }
        }
        raw.execSQL("PRAGMA user_version = $version")
        raw.close()
        return fixture
    }

    private fun clearBackupPreferences() = runBlocking {
        SomnPreferencesRepository(context, EncryptionUtils()).clearAll()
    }

    // ---- Helpers ----

    private fun header(file: File, size: Int = 16): ByteArray =
        file.inputStream().use { input ->
            ByteArray(size).also { buffer ->
                var offset = 0
                while (offset < size) {
                    val read = input.read(buffer, offset, size - offset)
                    if (read == -1) break
                    offset += read
                }
            }
        }

    private fun openDatabase(): SleepDatabase =
        Room.databaseBuilder(context, SleepDatabase::class.java, SleepDatabase.DATABASE_NAME)
            .openHelperFactory(SupportOpenHelperFactory(keyManager.getOrCreatePassphrase()))
            .addMigrations(*ALL_MIGRATIONS)
            .build()

    private suspend fun insertMarkerSession() {
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = markerStart,
                endTimeMillis = markerStart + 28_800_000L,
                sleepDurationMinutes = 465,
                isCompleted = true
            )
        )
    }

    /**
     * Counts marker rows by opening the file directly, bypassing Room's cache and the WAL.
     * Opens with the test key: the live file is SQLCipher-encrypted exactly like production.
     *
     * The key must be applied by the open-helper factory before any read (mirroring
     * DatabaseKeyManager.useKeyedDatabase). Opening unkeyed and issuing PRAGMA key after
     * the lazy open reads the encrypted header first and every query then fails with
     * "file is not a database" - the helper bug that kept this suite silently red.
     */
    private fun markerRowsIn(file: File): Int {
        if (!file.exists()) return 0
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(file.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(SleepDatabase.SCHEMA_VERSION) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        return SupportOpenHelperFactory(keyManager.getOrCreatePassphrase()).create(config).use { helper ->
            helper.writableDatabase.query(
                "SELECT COUNT(*) FROM sleep_sessions WHERE startTimeMillis = ?",
                arrayOf(markerStart.toString())
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        }
    }

    private fun writeEncryptedBackup(): File {
        repository.checkpointWal()
        val kek = portableCrypto.deriveKek(passphrase.toCharArray())
        val backup = File(context.cacheDir, "backup-test-db.enc")
        repository.databaseFile().inputStream().use { input ->
            backup.outputStream().use { output -> portableCrypto.encrypt(input, output, kek) }
        }
        return backup
    }

    private fun deleteDatabaseFiles() {
        val base = context.getDatabasePath(SleepDatabase.DATABASE_NAME)
        listOf(base, File("${base.path}-wal"), File("${base.path}-shm")).forEach { it.delete() }
    }
}
