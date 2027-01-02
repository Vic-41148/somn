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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
 * F-R2 / F-R7 wiring in [SettingsViewModel]: a restore that needs a safety-copy
 * destination remembers the attempt (uri + passphrase) so choosing a file retries
 * the same restore, and cancelling it leaves nothing pending. A restart is forced
 * after a successful swap and after any failure that happened once Room was closed;
 * failures before the swap, and the needs-destination pause, must not restart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class RestoreRetryAndRestartTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: RecordingPreferencesRepository

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    private class RecordingPreferencesRepository(
        context: Context,
        encryptionUtils: EncryptionUtils
    ) : SomnPreferencesRepository(context, encryptionUtils) {
        var persistedPassphrase: String? = null
        var offerValueDuringPersist: String? = null
        var onPersist: (() -> Unit)? = null

        override suspend fun updateBackupPassphrase(passphrase: String) {
            onPersist?.invoke()
            persistedPassphrase = passphrase
        }
    }

    private class StubBackupRepository(
        context: Context,
        preferences: SomnPreferencesRepository,
        database: SleepDatabase,
        private val result: RestoreResult
    ) : BackupRepository(
        context = context,
        preferencesRepository = preferences,
        database = database,
        portableCrypto = PortableCrypto(),
        keyManager = DatabaseKeyManager(context, EncryptionUtils()),
        alarmScheduler = NoopScheduler
    ) {
        override suspend fun restoreDatabase(
            backupUri: Uri,
            passphrase: String?,
            safetyCopyDestinationUri: Uri?
        ): RestoreResult = result
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = RecordingPreferencesRepository(context, EncryptionUtils())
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

    // ---- Restart decision (F-R7) ----

    @Test
    fun successfulRestoreRequiresRestart() {
        assertTrue(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.SuccessRestartRequired()
            )
        )
    }

    @Test
    fun failureAfterTheDatabaseClosedRequiresRestart() {
        assertTrue(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.Failure("boom", databaseClosed = true)
            )
        )
    }

    @Test
    fun failureBeforeTheSwapDoesNotRequireRestart() {
        assertFalse(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.Failure("boom", databaseClosed = false)
            )
        )
    }

    @Test
    fun needsSafetyCopyDestinationDoesNotRequireRestart() {
        assertFalse(
            restoreRequiresRestart(
                BackupRepository.RestoreResult.NeedsSafetyCopyDestination
            )
        )
    }

    // ---- Pending retry (F-R2) ----

    @Test
    fun consumeReturnsTheStoredAttemptOnce() {
        val pending = PendingRestoreRetry()
        pending.store("content://backup", "KEY-1")

        assertTrue(pending.hasPending)
        assertEquals(PendingRestoreRetry.Attempt("content://backup", "KEY-1"), pending.consume())
        assertFalse(pending.hasPending)
        assertNull(pending.consume())
    }

    @Test
    fun clearDropsTheAttemptWithoutConsuming() {
        val pending = PendingRestoreRetry()
        pending.store("content://backup", null)
        pending.clear()

        assertFalse(pending.hasPending)
        assertNull(pending.consume())
    }

    @Test
    fun adoptKeyIsPersistedBeforeTheOfferIsCleared() {
        val adoptedKey = "adopted-key-123"
        val stubRepo = StubBackupRepository(
            context = context,
            preferences = preferences,
            database = database,
            result = BackupRepository.RestoreResult.SuccessRestartRequired(
                usedPassphrase = true,
                resolvedPassphrase = adoptedKey
            )
        )
        val viewModel = newViewModel(stubRepo)
        preferences.onPersist = {
            preferences.offerValueDuringPersist = viewModel.adoptRestoreKeyOffer.value
        }

        viewModel.restoreDatabase(Uri.parse("content://test/backup.enc"), "raw-key")
        awaitCondition { viewModel.adoptRestoreKeyOffer.value == adoptedKey }
        assertEquals(adoptedKey, viewModel.adoptRestoreKeyOffer.value)

        viewModel.confirmAdoptRestoreKey()
        awaitCondition { viewModel.adoptRestoreKeyOffer.value == null }

        assertEquals(adoptedKey, preferences.offerValueDuringPersist)
        assertEquals(adoptedKey, preferences.persistedPassphrase)
        assertNull(viewModel.adoptRestoreKeyOffer.value)
        assertEquals("Recovery key saved", viewModel.exportStatus.value)
    }

    @Test
    fun storingTwiceKeepsOnlyTheLatestAttempt() {
        val pending = PendingRestoreRetry()
        pending.store("content://first", "KEY-1")
        pending.store("content://second", null)

        assertEquals(PendingRestoreRetry.Attempt("content://second", null), pending.consume())
    }
}
