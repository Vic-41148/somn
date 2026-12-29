package dev.vic41148.somn.feature.settings

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.NasClientImpl
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.model.YamnetModelRepository
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.HabitLogRepository
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ExportCsvUseCase
import dev.vic41148.somn.core.domain.usecase.ExportJsonUseCase
import dev.vic41148.somn.core.domain.usecase.FilterDuplicateSessionsUseCase
import dev.vic41148.somn.core.domain.usecase.ImportSleepAsAndroidUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import dev.vic41148.somn.core.notifications.WindDownReminderScheduler
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import dev.vic41148.somn.feature.tracking.service.TrackingState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/**
 * 1.10: restore replaces the database file and closes Room, so it must refuse to run
 * while sleep tracking could still be writing epochs. The guard is checked before
 * [BackupRepository.restoreDatabase] is invoked, and a refusal leaves the live database
 * untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class RestoreTrackingGuardTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    private class RecordingBackupRepository(
        context: Context,
        preferences: SomnPreferencesRepository,
        database: SleepDatabase
    ) : BackupRepository(
        context = context,
        preferencesRepository = preferences,
        database = database,
        portableCrypto = PortableCrypto(),
        keyManager = DatabaseKeyManager(context, EncryptionUtils()),
        alarmScheduler = NoopScheduler
    ) {
        var restoreCalls = 0

        override suspend fun restoreDatabase(
            backupUri: Uri,
            passphrase: String?,
            safetyCopyDestinationUri: Uri?
        ): RestoreResult {
            restoreCalls++
            return RestoreResult.Failure("should not be called")
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        runBlocking { preferences.clearAll() }
        SleepTrackingService.resetStaticStateForTest()
    }

    @After
    fun tearDown() {
        SleepTrackingService.resetStaticStateForTest()
        runBlocking { preferences.clearAll() }
        database.close()
    }

    private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate() && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun newViewModel(backupRepository: BackupRepository): SettingsViewModel {
        val sleepRepository = SleepRepository(
            database,
            database.sleepSessionDao(),
            database.sleepEpochDao(),
            database.audioEventDao(),
            database.externalVitalsDao()
        )
        return SettingsViewModel(
            sleepRepository = sleepRepository,
            habitLogRepository = HabitLogRepository(database.habitLogDao()),
            preferencesRepository = preferences,
            backupRepository = backupRepository,
            exportCsv = ExportCsvUseCase(),
            nasClient = NasClientImpl(preferences),
            healthConnectRepository = HealthConnectRepository(
                HealthConnectManager(context), sleepRepository
            ),
            exportJson = ExportJsonUseCase(),
            importSleepAsAndroid = ImportSleepAsAndroidUseCase(),
            filterDuplicateSessions = FilterDuplicateSessionsUseCase(),
            calculateScore = CalculateSleepScoreUseCase(),
            portableCrypto = PortableCrypto(),
            userProfileRepository = UserProfileRepository(database.userProfileDao()),
            yamnetModelRepository = YamnetModelRepository(context),
            windDownScheduler = WindDownReminderScheduler(context, sleepRepository, preferences),
            alarmScheduler = NoopScheduler
        )
    }

    @Test
    fun idleTrackingDoesNotBlockRestore() {
        assertFalse(restoreBlockedByTracking(TrackingState.IDLE))
    }

    @Test
    fun activeTrackingBlocksRestore() {
        assertTrue(restoreBlockedByTracking(TrackingState.TRACKING))
    }

    @Test
    fun pausedTrackingBlocksRestore() {
        assertTrue(restoreBlockedByTracking(TrackingState.PAUSED))
    }

    @Test
    fun restoreDatabaseRefusesWhileTrackingWithoutCallingRepository() {
        val recordingRepo = RecordingBackupRepository(context, preferences, database)
        val viewModel = newViewModel(recordingRepo)
        SleepTrackingService.setTrackingStateForTest(TrackingState.TRACKING)

        viewModel.restoreDatabase(Uri.parse("content://test/backup.somn"), "passphrase")
        awaitCondition { viewModel.lastRestoreError.value != null }

        assertEquals(0, recordingRepo.restoreCalls)
        assertNotNull(viewModel.lastRestoreError.value)
        assertTrue(
            viewModel.lastRestoreError.value!!.contains("Stop sleep tracking", ignoreCase = true)
        )
        assertEquals(viewModel.lastRestoreError.value, viewModel.exportStatus.value)
        assertFalse(viewModel.restartRequired.value)
    }

    @Test
    fun restoreDatabaseRefusesWhilePausedWithoutCallingRepository() {
        val recordingRepo = RecordingBackupRepository(context, preferences, database)
        val viewModel = newViewModel(recordingRepo)
        SleepTrackingService.setTrackingStateForTest(TrackingState.PAUSED)

        viewModel.restoreDatabase(Uri.parse("content://test/backup.somn"), "passphrase")
        awaitCondition { viewModel.lastRestoreError.value != null }

        assertEquals(0, recordingRepo.restoreCalls)
        assertNotNull(viewModel.lastRestoreError.value)
        assertFalse(viewModel.restartRequired.value)
    }
}
