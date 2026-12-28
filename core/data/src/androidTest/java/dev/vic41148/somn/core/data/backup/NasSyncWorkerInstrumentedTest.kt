package dev.vic41148.somn.core.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.database.ALL_MIGRATIONS
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.dao.AudioEventDao
import dev.vic41148.somn.core.data.database.entity.AudioEventEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.NasConfig
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream

/**
 * Regression cover for F-B1: a successful NAS clip upload is a backup copy, not an offload.
 * The worker used to delete the local clip and clear its path after upload; with no download
 * path back to the phone, that destroyed the only playable copy of the recording.
 */
@RunWith(AndroidJUnit4::class)
class NasSyncWorkerInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val portableCrypto = PortableCrypto()
    private val passphrase = "TEST-PASS-PHRASE-0001"

    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var database: SleepDatabase
    private lateinit var repository: BackupRepository
    private lateinit var preferencesRepository: SomnPreferencesRepository
    private lateinit var clipFile: File

    @Before
    fun setUp() {
        deleteDatabaseFiles()
        keyManager = DatabaseKeyManager(context, EncryptionUtils())
        database = Room.databaseBuilder(context, SleepDatabase::class.java, SleepDatabase.DATABASE_NAME)
            .openHelperFactory(SupportOpenHelperFactory(keyManager.getOrCreatePassphrase()))
            .addMigrations(*ALL_MIGRATIONS)
            .build()
        preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils())
        repository = BackupRepository(
            context = context,
            preferencesRepository = preferencesRepository,
            database = database,
            portableCrypto = portableCrypto,
            keyManager = keyManager,
            alarmScheduler = object : AlarmScheduler {
                override fun schedule(alarm: Alarm) = Unit
                override fun cancel(alarmId: Long) = Unit
            }
        )
        runBlocking {
            preferencesRepository.clearAll()
            preferencesRepository.updateNasEnabled(true)
            preferencesRepository.updateNasHost("nas.example")
            preferencesRepository.updateBackupPassphrase(passphrase)
            // A row and a real database file, so the worker's snapshot step has something to send.
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = 1_753_900_000_000L,
                    endTimeMillis = 1_753_900_000_000L + 28_800_000L,
                    sleepDurationMinutes = 465,
                    isCompleted = true
                )
            )
        }
        clipFile = File(context.cacheDir, "nas-worker-test.wav").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
    }

    @After
    fun tearDown() {
        runBlocking { runCatching { preferencesRepository.clearAll() } }
        runCatching { database.close() }
        deleteDatabaseFiles()
        clipFile.delete()
    }

    @Test
    fun successfulClipUploadKeepsTheLocalFileAndItsPath() = runBlocking {
        val event = AudioEventEntity(
            id = 7L,
            sessionId = 42L,
            // Older than the worker's 24h unsynced cutoff.
            timestampMillis = System.currentTimeMillis() - 48L * 3600 * 1000,
            durationSeconds = 12,
            type = "SNORING",
            intensityDecibels = 40,
            clipPath = clipFile.absolutePath,
            syncedToNas = false
        )
        val dao = FakeAudioEventDao(listOf(event))
        val nas = FakeNasClient()

        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = NasSyncWorker(
                appContext,
                workerParameters,
                dao,
                nas,
                portableCrypto,
                repository,
                preferencesRepository,
                AudioClipStore(context, EncryptionUtils())
            )
        }
        val worker = TestListenableWorkerBuilder.from(context, NasSyncWorker::class.java)
            .setWorkerFactory(factory)
            .build()

        val result = worker.doWork()

        assertThat(result).isInstanceOf(ListenableWorker.Result.Success::class.java)
        assertThat(nas.uploads).contains("clips/42/nas-worker-test.wav.enc")
        // The regression: file and recorded path must both survive a successful upload.
        assertThat(clipFile.exists()).isTrue()
        assertThat(clipFile.readBytes()).isEqualTo(byteArrayOf(1, 2, 3, 4, 5))
        val stored = dao.event(7L)
        assertThat(stored.syncedToNas).isTrue()
        assertThat(stored.clipPath).isEqualTo(clipFile.absolutePath)
        assertThat(dao.clearClipPathCalls).isEqualTo(0)
    }

    /**
     * P1-2: a clip whose file is missing locally (e.g. a restored database pointing
     * at files this install never had) must NOT be marked synced — if the file ever
     * reappears at its recorded path a later run still has to upload it.
     */
    @Test
    fun missingLocalClipStaysUnsyncedInsteadOfBeingMarkedSynced() = runBlocking {
        val missing = File(context.cacheDir, "nas-worker-missing.wav")
        if (missing.exists()) missing.delete()
        val event = AudioEventEntity(
            id = 8L,
            sessionId = 42L,
            timestampMillis = System.currentTimeMillis() - 48L * 3600 * 1000,
            durationSeconds = 12,
            type = "SNORING",
            intensityDecibels = 40,
            clipPath = missing.absolutePath,
            syncedToNas = false
        )
        val dao = FakeAudioEventDao(listOf(event))
        val nas = FakeNasClient()

        val result = worker(dao, nas).doWork()

        assertThat(result).isInstanceOf(ListenableWorker.Result.Success::class.java)
        assertThat(nas.uploads).doesNotContain("clips/42/nas-worker-missing.wav.enc")
        assertThat(dao.event(8L).syncedToNas).isFalse()
    }

    @Test
    fun dbSnapshotUsesAnInstallAndTimestampNameNotTheLegacyName() = runBlocking {
        val nas = FakeNasClient()
        val installId = preferencesRepository.getOrCreateBackupInstallId()

        val result = worker(FakeAudioEventDao(emptyList()), nas).doWork()

        assertThat(result).isInstanceOf(ListenableWorker.Result.Success::class.java)
        assertThat(nas.uploads).doesNotContain("db/sleep_tracker.db.enc")
        val today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"))
        // Timestamped name: a second sync the same day writes a new object instead of
        // overwriting this snapshot.
        val timestamped = Regex("""db/somn-backup-$installId-$today-\d{6}-[0-9a-f]+\.db\.enc""")
        assertThat(nas.uploads.filter { it.startsWith("db/") }.any { timestamped.matches(it) })
            .isTrue()
    }

    @Test
    fun twoInstallsSyncingToOneServerLeaveBothHistories() = runBlocking {
        val nas = FakeNasClient()
        val dao = FakeAudioEventDao(emptyList())

        val firstInstallId = preferencesRepository.getOrCreateBackupInstallId()
        assertThat(worker(dao, nas).doWork())
            .isInstanceOf(ListenableWorker.Result.Success::class.java)

        // A reinstall is a new install: prefs (including the install ID) are gone,
        // the user configures the same server again, and syncs the same history.
        preferencesRepository.clearAll()
        preferencesRepository.updateNasEnabled(true)
        preferencesRepository.updateNasHost("nas.example")
        preferencesRepository.updateBackupPassphrase(passphrase)
        val secondInstallId = preferencesRepository.getOrCreateBackupInstallId()
        assertThat(secondInstallId).isNotEqualTo(firstInstallId)

        assertThat(worker(dao, nas).doWork())
            .isInstanceOf(ListenableWorker.Result.Success::class.java)

        val today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"))
        val firstPattern = Regex("""db/somn-backup-$firstInstallId-$today-\d{6}-[0-9a-f]+\.db\.enc""")
        val secondPattern = Regex("""db/somn-backup-$secondInstallId-$today-\d{6}-[0-9a-f]+\.db\.enc""")
        assertThat(nas.uploads.any { firstPattern.matches(it) }).isTrue()
        assertThat(nas.uploads.any { secondPattern.matches(it) }).isTrue()
    }

    @Test
    fun emptyDatabaseSkipsTheDbSnapshotUpload() = runBlocking {
        database.clearAllTables()
        val nas = FakeNasClient()

        val result = worker(FakeAudioEventDao(emptyList()), nas).doWork()

        // Nothing to send must not fail the run, and must not replace a server
        // snapshot with an empty database.
        assertThat(result).isInstanceOf(ListenableWorker.Result.Success::class.java)
        assertThat(nas.uploads.filter { it.startsWith("db/") }).isEmpty()
    }

    private fun worker(dao: FakeAudioEventDao, nas: FakeNasClient): NasSyncWorker {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = NasSyncWorker(
                appContext,
                workerParameters,
                dao,
                nas,
                portableCrypto,
                repository,
                preferencesRepository,
                AudioClipStore(context, EncryptionUtils())
            )
        }
        return TestListenableWorkerBuilder.from(context, NasSyncWorker::class.java)
            .setWorkerFactory(factory)
            .build()
    }

    private fun deleteDatabaseFiles() {
        val base = context.getDatabasePath(SleepDatabase.DATABASE_NAME)
        listOf(base, File("${base.path}-wal"), File("${base.path}-shm")).forEach { it.delete() }
    }

    private class FakeNasClient : NasClient {
        val uploads = mutableListOf<String>()

        override suspend fun testConnection(config: NasConfig): NasTestResult = NasTestResult.Success

        override suspend fun uploadDetailed(
            config: NasConfig,
            remotePath: String,
            data: InputStream,
            length: Long
        ): NasUploadResult {
            data.readBytes()
            uploads += remotePath
            return NasUploadResult.Success
        }

        override suspend fun listFiles(config: NasConfig, remotePath: String): List<String> =
            uploads.toList()

        override suspend fun delete(config: NasConfig, remotePath: String): Boolean = true
    }

    private class FakeAudioEventDao(initial: List<AudioEventEntity>) : AudioEventDao {
        private val events = initial.associateBy { it.id }.toMutableMap()

        var clearClipPathCalls = 0
            private set

        fun event(id: Long): AudioEventEntity = events.getValue(id)

        override suspend fun insert(event: AudioEventEntity): Long {
            events[event.id] = event
            return event.id
        }

        override suspend fun insertAll(events: List<AudioEventEntity>) {
            events.forEach { this.events[it.id] = it }
        }

        override fun observeBySession(sessionId: Long): Flow<List<AudioEventEntity>> = flowOf(emptyList())

        override suspend fun getBySession(sessionId: Long): List<AudioEventEntity> = emptyList()

        override fun getBySessionSync(sessionId: Long): List<AudioEventEntity> = emptyList()

        override suspend fun getCountBySessionAndType(sessionId: Long, type: String): Int = 0

        override suspend fun getUnsyncedAudioEventsOlderThan(cutoffMillis: Long): List<AudioEventEntity> =
            events.values.filter { !it.syncedToNas && it.clipPath != null && it.timestampMillis < cutoffMillis }

        override suspend fun markSynced(id: Long) {
            events[id] = events.getValue(id).copy(syncedToNas = true)
        }

        override suspend fun clearClipPath(id: Long) {
            clearClipPathCalls++
            events[id] = events.getValue(id).copy(clipPath = null)
        }

        override suspend fun getEventsWithClipsOlderThan(cutoffMillis: Long): List<AudioEventEntity> =
            events.values.filter { it.clipPath != null && it.timestampMillis < cutoffMillis }

        override suspend fun getEventsWithClips(): List<AudioEventEntity> =
            events.values.filter { it.clipPath != null }

        override suspend fun deleteBySession(sessionId: Long) {
            events.values.removeAll { it.sessionId == sessionId }
        }
    }
}
