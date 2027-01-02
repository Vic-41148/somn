package dev.vic41148.somn.core.data.repository

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.backup.TestAndroidKeyStore
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupWalCheckpointTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var backupDir: File
    private lateinit var scratchDir: File

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        TestAndroidKeyStore.install()
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(SleepDatabase.DATABASE_NAME)
        backupDir = Files.createTempDirectory("wal-backup-dest").toFile()
        scratchDir = Files.createTempDirectory("wal-backup-scratch").toFile()
        database = Room.databaseBuilder(context, SleepDatabase::class.java, SleepDatabase.DATABASE_NAME)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        runBlocking { SomnPreferencesRepository(context, EncryptionUtils()).clearAll() }
        if (this::database.isInitialized) database.close()
        context.deleteDatabase(SleepDatabase.DATABASE_NAME)
        if (this::backupDir.isInitialized) backupDir.deleteRecursively()
        if (this::scratchDir.isInitialized) scratchDir.deleteRecursively()
        TestAndroidKeyStore.uninstall()
    }

    @Test
    fun performSilentBackup_checkpointsWalBeforeExportingStandaloneSnapshot() = runBlocking {
        // Initialize schema and flush any initial DDL frames, then disable auto-checkpoint so
        // the newly inserted night stays solely in -wal until performSilentBackup checkpoints.
        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        database.openHelper.writableDatabase.query("PRAGMA wal_autocheckpoint = 0").use { it.moveToFirst() }

        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = 1_750_000_000_000L,
                endTimeMillis = 1_750_028_800_000L,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                sleepScore = 90,
                notes = "wal-only-row",
                isCompleted = true
            )
        )
        assertThat(sessionId).isGreaterThan(0L)

        val liveDbFile = context.getDatabasePath(SleepDatabase.DATABASE_NAME)
        val beforeCopy = File(scratchDir, "before-backup.db")
        liveDbFile.copyTo(beforeCopy, overwrite = true)
        assertThat(countRowsStandalone(beforeCopy)).isEqualTo(0)

        val encryption = EncryptionUtils()
        val preferences = SomnPreferencesRepository(context, encryption)
        preferences.clearAll()
        preferences.updateBackupUri(Uri.fromFile(backupDir).toString())
        val keyManager = DatabaseKeyManager(context, encryption).apply { nativeLoader = {} }
        val repo = BackupRepository(
            context = context,
            preferencesRepository = preferences,
            database = database,
            portableCrypto = PortableCrypto(),
            keyManager = keyManager,
            alarmScheduler = NoopScheduler
        ).apply {
            resolveDocumentTree = { _, _ -> DocumentFile.fromFile(backupDir) }
        }

        var rowsVisibleBeforeExport = -1
        repo.beforeSilentExportHook = {
            val midCopy = File(scratchDir, "mid-backup.db")
            liveDbFile.copyTo(midCopy, overwrite = true)
            rowsVisibleBeforeExport = countRowsStandalone(midCopy)
        }

        val result = repo.performSilentBackup()
        assertThat(result).isEqualTo(BackupRepository.BackupResult.Success)
        assertThat(rowsVisibleBeforeExport).isEqualTo(1)

        val writtenDb = backupDir.listFiles()
            ?.single { it.name.startsWith("somn-backup-") }
        assertThat(writtenDb).isNotNull()
        assertThat(countRowsStandalone(writtenDb!!)).isEqualTo(1)
    }

    private fun countRowsStandalone(dbFile: File): Int {
        val opened = SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        return try {
            opened.rawQuery("SELECT COUNT(*) FROM sleep_sessions", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
        } finally {
            opened.close()
        }
    }
}
