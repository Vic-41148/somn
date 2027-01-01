package dev.vic41148.somn.feature.settings

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Verifies #210 Home card visibility preferences persist in [SomnPreferencesRepository]
 * and flow through [SettingsViewModel].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class HomeCardTogglesTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var viewModel: SettingsViewModel

    private class NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        if (java.security.Security.getProvider("AndroidKeyStore") == null) {
            java.security.Security.addProvider(SettingsViewModelWipeTest.FakeAndroidKeyStoreProvider())
        }
        context = ApplicationProvider.getApplicationContext()
        runCatching {
            androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        }
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        runBlocking { preferences.clearAll() }
        val sleepRepository = SleepRepository(
            database,
            database.sleepSessionDao(),
            database.sleepEpochDao(),
            database.audioEventDao(),
            database.externalVitalsDao()
        )
        val scheduler = NoopScheduler()
        val backupRepository = BackupRepository(
            context,
            preferences,
            database,
            PortableCrypto(),
            DatabaseKeyManager(context, EncryptionUtils()),
            scheduler
        )
        viewModel = SettingsViewModel(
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
            alarmScheduler = scheduler
        )
    }

    @After
    fun tearDown() {
        runBlocking { preferences.clearAll() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun `home card visibility preferences default to true and toggle independently`() {
        runBlocking {
            assertThat(preferences.showHomeThisWeek.first()).isTrue()
            assertThat(preferences.showHomeWeeklyRhythm.first()).isTrue()
            assertThat(preferences.showHomeSleepDebt.first()).isTrue()
            assertThat(preferences.showHomeWindDown.first()).isTrue()
            assertThat(preferences.showHomeSmartAlarm.first()).isTrue()
            assertThat(preferences.showHomeDiary.first()).isTrue()
        }

        viewModel.updateShowHomeThisWeek(false)
        viewModel.updateShowHomeWeeklyRhythm(false)
        viewModel.updateShowHomeSleepDebt(false)
        viewModel.updateShowHomeWindDown(false)
        viewModel.updateShowHomeSmartAlarm(false)
        viewModel.updateShowHomeDiary(false)
        assertThat(
            pumpUntil(5_000) {
                !viewModel.settings.value.showHomeThisWeek &&
                    !viewModel.settings.value.showHomeWeeklyRhythm &&
                    !viewModel.settings.value.showHomeSleepDebt &&
                    !viewModel.settings.value.showHomeWindDown &&
                    !viewModel.settings.value.showHomeSmartAlarm &&
                    !viewModel.settings.value.showHomeDiary
            }
        ).isTrue()

        runBlocking {
            assertThat(preferences.showHomeThisWeek.first()).isFalse()
            assertThat(preferences.showHomeWeeklyRhythm.first()).isFalse()
            assertThat(preferences.showHomeSleepDebt.first()).isFalse()
            assertThat(preferences.showHomeWindDown.first()).isFalse()
            assertThat(preferences.showHomeSmartAlarm.first()).isFalse()
            assertThat(preferences.showHomeDiary.first()).isFalse()
        }

        viewModel.updateShowHomeSleepDebt(true)
        assertThat(pumpUntil(5_000) { viewModel.settings.value.showHomeSleepDebt }).isTrue()

        assertThat(viewModel.settings.value.showHomeSleepDebt).isTrue()
        assertThat(viewModel.settings.value.showHomeThisWeek).isFalse()
        assertThat(viewModel.settings.value.showHomeWeeklyRhythm).isFalse()
        assertThat(viewModel.settings.value.showHomeWindDown).isFalse()
        assertThat(viewModel.settings.value.showHomeSmartAlarm).isFalse()
        assertThat(viewModel.settings.value.showHomeDiary).isFalse()
    }

    @Test
    fun `sleep detail screenshot preference defaults to false and toggles through settings`() {
        runBlocking {
            assertThat(preferences.allowSleepDetailScreenshots.first()).isFalse()
        }

        viewModel.updateAllowSleepDetailScreenshots(true)
        assertThat(pumpUntil(5_000) { viewModel.settings.value.allowSleepDetailScreenshots }).isTrue()
        runBlocking {
            assertThat(preferences.allowSleepDetailScreenshots.first()).isTrue()
        }

        viewModel.updateAllowSleepDetailScreenshots(false)
        assertThat(pumpUntil(5_000) { !viewModel.settings.value.allowSleepDetailScreenshots }).isTrue()
        runBlocking {
            assertThat(preferences.allowSleepDetailScreenshots.first()).isFalse()
        }
    }

    @Test
    fun `save audio clips preference defaults to false and toggles through settings`() {
        runBlocking {
            assertThat(preferences.saveAudioClips.first()).isFalse()
        }
        assertThat(viewModel.settings.value.saveAudioClips).isFalse()

        viewModel.updateSaveAudioClips(true)
        assertThat(pumpUntil(5_000) { viewModel.settings.value.saveAudioClips }).isTrue()
        runBlocking {
            assertThat(preferences.saveAudioClips.first()).isTrue()
        }

        viewModel.updateSaveAudioClips(false)
        assertThat(pumpUntil(5_000) { !viewModel.settings.value.saveAudioClips }).isTrue()
        runBlocking {
            assertThat(preferences.saveAudioClips.first()).isFalse()
        }
    }

    @Test
    fun `unrelated csv import populates warnings and clear empties them`() {
        val uri = android.net.Uri.parse("content://test/not-sleep-as-android.csv")
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            uri,
            java.io.ByteArrayInputStream("foo,bar\n1,2\n3,4\n".toByteArray(Charsets.UTF_8))
        )

        viewModel.importSleepAsAndroidFile(context, uri)

        assertThat(pumpUntil(5_000) { viewModel.importWarnings.value.isNotEmpty() }).isTrue()
        assertThat(viewModel.importWarnings.value.first()).contains("From")

        viewModel.clearImportWarnings()
        assertThat(viewModel.importWarnings.value).isEmpty()
    }

    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (condition()) return true
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        return condition()
    }
}
