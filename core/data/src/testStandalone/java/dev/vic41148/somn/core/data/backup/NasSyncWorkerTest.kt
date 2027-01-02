package dev.vic41148.somn.core.data.backup

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.AudioEventEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.NasConfig
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NasSyncWorkerTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var portableCrypto: PortableCrypto
    private lateinit var clipDir: File
    private lateinit var backupDir: File
    private lateinit var fakeNas: FakeNasClient
    private val alertedStreaks = mutableListOf<Int>()

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    private class FakeNasClient(
        var uploadHandler: suspend (String, InputStream, Long) -> NasUploadResult = { _, _, _ ->
            NasUploadResult.Success
        }
    ) : NasClient {
        val uploadedPaths = mutableListOf<String>()

        override suspend fun testConnection(config: NasConfig): NasTestResult = NasTestResult.Success

        override suspend fun uploadDetailed(
            config: NasConfig,
            remotePath: String,
            data: InputStream,
            length: Long
        ): NasUploadResult {
            uploadedPaths += remotePath
            return uploadHandler(remotePath, data, length)
        }

        override suspend fun listFiles(config: NasConfig, remotePath: String): List<String> = emptyList()

        override suspend fun delete(config: NasConfig, remotePath: String): Boolean = true
    }

    @Before
    fun setUp() {
        TestAndroidKeyStore.install()
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(SleepDatabase.DATABASE_NAME)
        database = Room.databaseBuilder(context, SleepDatabase::class.java, SleepDatabase.DATABASE_NAME)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        preferences = SomnPreferencesRepository(context, encryption)
        portableCrypto = PortableCrypto()
        clipDir = Files.createTempDirectory("nas-worker-clips").toFile()
        backupDir = Files.createTempDirectory("nas-worker-backup").toFile()
        fakeNas = FakeNasClient()
        alertedStreaks.clear()
        runBlocking {
            preferences.clearAll()
            preferences.updateNasEnabled(true)
            preferences.updateNasHost("nas.example.test")
            preferences.updateNasPort(443)
            preferences.updateNasPath("/somn")
            preferences.updateNasUsername("tester")
            preferences.updateNasProtocol("WEBDAV")
            preferences.updateNasUseHttps(true)
            preferences.updateBackupPassphrase(portableCrypto.generateRecoveryKey())
        }
    }

    @After
    fun tearDown() {
        runBlocking { preferences.clearAll() }
        if (this::database.isInitialized) database.close()
        context.deleteDatabase(SleepDatabase.DATABASE_NAME)
        if (this::clipDir.isInitialized) clipDir.deleteRecursively()
        if (this::backupDir.isInitialized) backupDir.deleteRecursively()
        TestAndroidKeyStore.uninstall()
    }

    private fun buildWorker(
        runAttemptCount: Int = 0,
        backupRepoOverride: BackupRepository? = null
    ): NasSyncWorker {
        val encryption = EncryptionUtils()
        val keyManager = DatabaseKeyManager(context, encryption).apply { nativeLoader = {} }
        val backupRepo = backupRepoOverride ?: BackupRepository(
            context = context,
            preferencesRepository = preferences,
            database = database,
            portableCrypto = portableCrypto,
            keyManager = keyManager,
            alarmScheduler = NoopScheduler,
            backupFailureNotifier = BackupFailureNotifier { streak -> alertedStreaks += streak }
        )
        val audioClipStore = AudioClipStore(context, encryption)
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = NasSyncWorker(
                appContext = appContext,
                params = workerParameters,
                audioEventDao = database.audioEventDao(),
                nasClient = fakeNas,
                portableCrypto = portableCrypto,
                backupRepository = backupRepo,
                preferencesRepository = preferences,
                audioClipStore = audioClipStore
            )
        }
        return TestListenableWorkerBuilder<NasSyncWorker>(context)
            .setRunAttemptCount(runAttemptCount)
            .setWorkerFactory(factory)
            .build()
    }

    private suspend fun insertOldClipEvent(clipPath: String): Long {
        val oldTime = 1_600_000_000_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = oldTime,
                endTimeMillis = oldTime + 28_800_000L,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                isCompleted = true
            )
        )
        return database.audioEventDao().insert(
            AudioEventEntity(
                sessionId = sessionId,
                timestampMillis = oldTime + 1_000L,
                durationSeconds = 3,
                type = "SNORE",
                intensityDecibels = 55,
                clipPath = clipPath,
                syncedToNas = false
            )
        )
    }

    @Test
    fun transientClipUploadFailure_retriesAndLeavesLocalClipUnsynced() = runBlocking {
        val clipFile = File(clipDir, "snore_1_1.wav").apply { writeBytes(ByteArray(64) { 7 }) }
        val eventId = insertOldClipEvent(clipFile.absolutePath)
        fakeNas.uploadHandler = { _, _, _ ->
            NasUploadResult.Failure(NasTestResult.Stage.PUT, httpCode = 503)
        }

        val result = buildWorker(runAttemptCount = 0).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.retry())
        assertThat(clipFile.exists()).isTrue()
        val stored = database.audioEventDao().getUnsyncedAudioEventsOlderThan(Long.MAX_VALUE)
            .single { it.id == eventId }
        assertThat(stored.syncedToNas).isFalse()
    }

    @Test
    fun exhaustedRetries_failsWithNasReasonAndLocalFailureStreakAlertsAtThree(): Unit = runBlocking {
        val clipFile = File(clipDir, "snore_1_2.wav").apply { writeBytes(ByteArray(64) { 3 }) }
        insertOldClipEvent(clipFile.absolutePath)
        fakeNas.uploadHandler = { _, _, _ ->
            NasUploadResult.Failure(NasTestResult.Stage.PUT, httpCode = 500)
        }

        val result = buildWorker(runAttemptCount = 3).doWork()

        assertThat(result).isInstanceOf(ListenableWorker.Result.Failure::class.java)
        val data = result.outputData
        assertThat(data.getString(NasSyncWorker.KEY_FAILURE_REASON))
            .isEqualTo(NasSyncWorker.FAILURE_NAS_FAILED)
        assertThat(data.getString(NasSyncWorker.KEY_FAILURE_DETAIL))
            .contains("PUT HTTP 500")

        // Three consecutive local backup failures must fire the BackupFailureNotifier alert.
        val unwritableDir = File(backupDir, "missing-folder")
        preferences.updateBackupUri(Uri.fromFile(unwritableDir).toString())
        val encryption = EncryptionUtils()
        val keyManager = DatabaseKeyManager(context, encryption).apply { nativeLoader = {} }
        val backupRepo = BackupRepository(
            context = context,
            preferencesRepository = preferences,
            database = database,
            portableCrypto = portableCrypto,
            keyManager = keyManager,
            alarmScheduler = NoopScheduler,
            backupFailureNotifier = BackupFailureNotifier { streak -> alertedStreaks += streak }
        ).apply {
            resolveDocumentTree = { _, _ -> DocumentFile.fromFile(unwritableDir) }
        }

        repeat(3) {
            val outcome = backupRepo.performSilentBackup()
            assertThat(outcome).isInstanceOf(BackupRepository.BackupResult.Failure::class.java)
        }
        assertThat(alertedStreaks).containsExactly(3)
    }

    @Test
    fun missingLocalClipFile_leavesEventUnsyncedWithoutFailingWorker() = runBlocking {
        val missingPath = File(clipDir, "does-not-exist.wav").absolutePath
        val eventId = insertOldClipEvent(missingPath)
        // Upload succeeds for the DB snapshot (which runs after clip loop).
        fakeNas.uploadHandler = { _, _, _ -> NasUploadResult.Success }

        val result = buildWorker(runAttemptCount = 0).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val unsynced = database.audioEventDao().getUnsyncedAudioEventsOlderThan(Long.MAX_VALUE)
        assertThat(unsynced.any { it.id == eventId && !it.syncedToNas }).isTrue()
        assertThat(fakeNas.uploadedPaths.none { it.startsWith("clips/") }).isTrue()
    }

    @Test
    fun cancellationDuringUpload_isRethrownAndNeverSwallowed() = runBlocking {
        val clipFile = File(clipDir, "snore_1_3.wav").apply { writeBytes(ByteArray(32) { 1 }) }
        insertOldClipEvent(clipFile.absolutePath)
        fakeNas.uploadHandler = { _, _, _ -> throw CancellationException("worker cancelled") }

        var thrown: Throwable? = null
        try {
            buildWorker(runAttemptCount = 0).doWork()
        } catch (e: CancellationException) {
            thrown = e
        }
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
    }
}
