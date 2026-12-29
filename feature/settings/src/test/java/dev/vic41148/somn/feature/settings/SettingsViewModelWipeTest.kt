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
import dev.vic41148.somn.core.data.database.entity.AlarmEntity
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File

/**
 * Drives the real [SettingsViewModel.wipeEverything] under Robolectric with real
 * repositories over an in-memory Room database. Removing the cancel/tables/sweep
 * calls from wipeEverything fails these tests (RV-M6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsViewModelWipeTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var sleepRepository: SleepRepository
    private lateinit var backupRepository: BackupRepository
    private lateinit var viewModel: SettingsViewModel
    private lateinit var recordingScheduler: RecordingScheduler

    private class RecordingScheduler : AlarmScheduler {
        val cancelledIds = mutableListOf<Long>()
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) {
            cancelledIds.add(alarmId)
        }
    }

    /**
     * In-memory stand-in for the AndroidKeyStore JCA provider (absent under
     * Robolectric). Only the KeyStore service is faked, pre-seeded with a key under
     * EncryptionUtils' alias, so its getEntry path returns without ever invoking a
     * KeyGenerator (whose SPI class is not in the Android stub jar).
     */
    class FakeKeyStoreSpi : java.security.KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?) = keys[alias]
        override fun engineGetEntry(
            alias: String,
            password: java.security.KeyStore.ProtectionParameter?
        ): java.security.KeyStore.Entry? =
            keys[alias]?.let { java.security.KeyStore.SecretKeyEntry(it) }

        override fun engineSetKeyEntry(
            alias: String, key: java.security.Key?, password: CharArray?,
            chain: Array<out java.security.cert.Certificate>?
        ) {
            if (key is javax.crypto.SecretKey) keys[alias] = key
        }

        override fun engineSetKeyEntry(
            alias: String, key: ByteArray?, chain: Array<out java.security.cert.Certificate>?
        ) = Unit

        override fun engineSetCertificateEntry(
            alias: String, cert: java.security.cert.Certificate?
        ) = Unit

        override fun engineDeleteEntry(alias: String) {
            keys.remove(alias)
        }

        override fun engineAliases(): java.util.Enumeration<String> =
            java.util.Collections.enumeration(keys.keys)
        override fun engineContainsAlias(alias: String) = keys.containsKey(alias)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(alias: String) = keys.containsKey(alias)
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateAlias(cert: java.security.cert.Certificate?) = null
        override fun engineGetCreationDate(alias: String) = java.util.Date()
        override fun engineGetCertificate(alias: String): java.security.cert.Certificate? = null
        override fun engineGetCertificateChain(alias: String): Array<java.security.cert.Certificate>? = null
        override fun engineLoad(stream: java.io.InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: java.io.OutputStream?, password: CharArray?) = Unit

        companion object {
            val keys = mutableMapOf<String, javax.crypto.SecretKey>().apply {
                val bytes = ByteArray(32)
                java.security.SecureRandom().nextBytes(bytes)
                put("somn_backup_key", javax.crypto.spec.SecretKeySpec(bytes, "AES"))
            }
        }
    }

    class FakeAndroidKeyStoreProvider : java.security.Provider(
        "AndroidKeyStore", 1.0, "in-memory test provider"
    ) {
        init {
            putService(
                java.security.Provider.Service(
                    this, "KeyStore", "AndroidKeyStore",
                    FakeKeyStoreSpi::class.java.name, null, null
                )
            )
        }
    }

    @Before
    fun setUp() {
        if (java.security.Security.getProvider("AndroidKeyStore") == null) {
            java.security.Security.addProvider(FakeAndroidKeyStoreProvider())
        }
        context = ApplicationProvider.getApplicationContext()
        runCatching {
            androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        }
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        sleepRepository = SleepRepository(
            database,
            database.sleepSessionDao(),
            database.sleepEpochDao(),
            database.audioEventDao(),
            database.externalVitalsDao()
        )
        recordingScheduler = RecordingScheduler()
        backupRepository = BackupRepository(
            context,
            preferences,
            database,
            PortableCrypto(),
            DatabaseKeyManager(context, EncryptionUtils()),
            recordingScheduler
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
            alarmScheduler = recordingScheduler
        )
        runBlocking { preferences.clearAll() }
    }

    @Test
    fun wipeEverythingCancelsAlarmsClearsTablesSweepsClipsAndPrefs() {
        val enabledId: Long
        val disabledId: Long
        val clipFile = File(context.filesDir, "sleep_talk/clip.wav").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        runBlocking {
            enabledId = database.alarmDao().insert(
                AlarmEntity(hour = 7, minute = 0, label = "enabled", isEnabled = true)
            )
            disabledId = database.alarmDao().insert(
                AlarmEntity(hour = 8, minute = 30, label = "disabled", isEnabled = false)
            )
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = 1_753_900_000_000L,
                    endTimeMillis = 1_753_900_000_000L + 28_800_000L,
                    sleepDurationMinutes = 465,
                    isCompleted = true
                )
            )
            preferences.updateBackupUri("content://example/backup".toUri().toString())
        }

        viewModel.wipeEverything()
        pumpUntil(8_000) { viewModel.clipDeletionStatus.value == "All data deleted" }
        assertThat(viewModel.clipDeletionStatus.value).isEqualTo("All data deleted")

        assertThat(recordingScheduler.cancelledIds.toSet())
            .containsExactly(enabledId, disabledId)
        assertThat(clipFile.exists()).isFalse()
        runBlocking {
            assertThat(sleepRepository.getRecentSessions(10)).isEmpty()
            assertThat(preferences.backupUri.first()).isNull()
        }
        Unit
    }

    @Test
    fun wipeEverythingWaitsForTheBackupLock() {
        runBlocking {
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = 1_753_900_000_000L,
                    endTimeMillis = 1_753_900_000_000L + 28_800_000L,
                    sleepDurationMinutes = 465,
                    isCompleted = true
                )
            )
        }
        val holderScope = CoroutineScope(Dispatchers.IO)
        val holder = holderScope.async {
            backupRepository.withBackupLock { delay(30_000) }
        }
        // Let the holder acquire the mutex before the wipe starts.
        pumpFor(300)

        viewModel.wipeEverything()
        pumpFor(1_500)

        // While a backup (here: the lock holder) is in flight, the wipe must not
        // clear anything underneath it.
        runBlocking {
            assertThat(sleepRepository.getRecentSessions(1)).isNotEmpty()
        }

        runBlocking { holder.cancelAndJoin() }
        pumpUntil(8_000) { viewModel.clipDeletionStatus.value == "All data deleted" }
        assertThat(viewModel.clipDeletionStatus.value).isEqualTo("All data deleted")
        runBlocking {
            assertThat(sleepRepository.getRecentSessions(1)).isEmpty()
        }
        Unit
    }

    @Test
    fun wipeEverythingCompletesFilesAndPrefsEvenIfViewModelStoreClearedImmediately() {
        val backupDir = File(context.filesDir, "update_backups").apply { mkdirs() }
        val backupFile = File(backupDir, "somn-preupdate-20261225-000000.db").apply {
            writeBytes(byteArrayOf(7, 8, 9))
        }
        runBlocking {
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = 1_753_900_000_000L,
                    endTimeMillis = 1_753_900_000_000L + 28_800_000L,
                    sleepDurationMinutes = 465,
                    isCompleted = true
                )
            )
            preferences.updateBackupUri("content://example/backup".toUri().toString())
        }

        val store = androidx.lifecycle.ViewModelStore()
        val provider = androidx.lifecycle.ViewModelProvider(
            store,
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                    viewModel as T
            }
        )
        provider["wipe_vm", SettingsViewModel::class.java]

        viewModel.wipeEverything(context)
        // Simulate NavHost swapping to onboarding and clearing SettingsViewModel mid-wipe.
        store.clear()

        pumpUntil(8_000) {
            runBlocking { preferences.backupUri.first() == null && !backupFile.exists() }
        }

        assertThat(backupFile.exists()).isFalse()
        runBlocking {
            assertThat(sleepRepository.getRecentSessions(10)).isEmpty()
            assertThat(preferences.backupUri.first()).isNull()
        }
        Unit
    }

    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    private fun pumpFor(durationMs: Long) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(durationMs)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
