package dev.vic41148.somn.feature.settings

import android.content.Context
import android.os.Looper
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.NasClientImpl
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Regression test for F-38: CSV & ZIP exports must include all completed sessions without
 * silently truncating at 1,000 rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class FullArchiveExportTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var viewModel: SettingsViewModel

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        val preferences = SomnPreferencesRepository(context, encryption)
        val sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        val backupRepository = BackupRepository(
            context,
            preferences,
            database,
            PortableCrypto(),
            DatabaseKeyManager(context, encryption),
            NoopScheduler
        )
        val hcManager = HealthConnectManager(context)
        viewModel = SettingsViewModel(
            sleepRepository = sleepRepository,
            habitLogRepository = HabitLogRepository(database.habitLogDao()),
            preferencesRepository = preferences,
            backupRepository = backupRepository,
            exportCsv = ExportCsvUseCase(),
            nasClient = NasClientImpl(preferences),
            healthConnectRepository = HealthConnectRepository(hcManager, sleepRepository),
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

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun `exportCsvTo and exportAllDataZipTo include all 1050 sessions without truncating at 1000`() {
        val base = 1_700_000_000_000L
        runBlocking {
            val dao = database.sleepSessionDao()
            for (i in 0 until 1050) {
                dao.insert(
                    SleepSessionEntity(
                        startTimeMillis = base + i * 86_400_000L,
                        endTimeMillis = base + i * 86_400_000L + 28_800_000L,
                        sleepDurationMinutes = 480,
                        timeInBedMinutes = 480,
                        sleepEfficiency = 100f,
                        isCompleted = true
                    )
                )
            }
        }

        val csvFile = File(context.cacheDir, "full_export_test.csv").apply { delete() }
        viewModel.exportCsvTo(context, csvFile.toUri())
        val csvDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < csvDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (viewModel.exportStatus.value == "Export saved.") break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(viewModel.exportStatus.value).isEqualTo("Export saved.")
        val dataRows = csvFile.readLines().filter { it.isNotBlank() }.drop(1)
        assertThat(dataRows).hasSize(1050)

        viewModel.clearExportStatus()
        val zipFile = File(context.cacheDir, "full_export_test.zip").apply { delete() }
        viewModel.exportAllDataZipTo(context, zipFile.toUri())
        val zipDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < zipDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (viewModel.exportStatus.value == "Export saved.") break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(viewModel.exportStatus.value).isEqualTo("Export saved.")

        var zipCsvRows = 0
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "sleep_data_export.csv") {
                    val content = zis.readBytes().toString(Charsets.UTF_8)
                    zipCsvRows = content.lines().filter { it.isNotBlank() }.drop(1).size
                }
                entry = zis.nextEntry
            }
        }
        assertThat(zipCsvRows).isEqualTo(1050)
        csvFile.delete()
        zipFile.delete()
    }
}
