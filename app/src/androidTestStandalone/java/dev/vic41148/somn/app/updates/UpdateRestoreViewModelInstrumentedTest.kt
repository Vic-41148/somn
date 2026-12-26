package dev.vic41148.somn.app.updates

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.ALL_MIGRATIONS
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.update.UpdateBackupStore
import dev.vic41148.somn.core.domain.haptic.HapticsIntensity
import dev.vic41148.somn.core.domain.haptic.HapticsManager
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device cover for the post-update restore prompt ViewModel, driven through the
 * real repositories and a real database file — the same code the prompt dialog calls.
 */
@RunWith(AndroidJUnit4::class)
class UpdateRestoreViewModelInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val portableCrypto = PortableCrypto()

    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var repository: BackupRepository
    private lateinit var viewModel: UpdateRestoreViewModel

    private val markerStart = 1_753_900_000_000L

    private object NoHaptics : HapticsManager {
        override val enabled: Boolean = false
        override val intensity: HapticsIntensity = HapticsIntensity.STANDARD
        override fun tick() = Unit
        override fun confirm() = Unit
        override fun reject() = Unit
        override fun longPress() = Unit
        override fun backgroundComplete(gentle: Boolean) = Unit
        override fun preview() = Unit
    }

    private object NoAlarmScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        // The real application (SomnApp) has already opened the production database
        // and key file by the time a test runs, so unlike the core:data suite this
        // harness must reuse them and clear contents instead of deleting files.
        File(context.filesDir, "update_backups").deleteRecursively()
        keyManager = DatabaseKeyManager(context, EncryptionUtils())
        database = Room.databaseBuilder(context, SleepDatabase::class.java, SleepDatabase.DATABASE_NAME)
            .openHelperFactory(SupportOpenHelperFactory(keyManager.getOrCreatePassphrase()))
            .addMigrations(*ALL_MIGRATIONS)
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        repository = BackupRepository(
            context, preferences, database, portableCrypto, keyManager, NoAlarmScheduler
        )
        val sleepRepository = SleepRepository(
            database,
            database.sleepSessionDao(),
            database.sleepEpochDao(),
            database.audioEventDao(),
            database.externalVitalsDao()
        )
        val store = UpdateBackupStore(context, preferences, repository, portableCrypto)
        viewModel = UpdateRestoreViewModel(preferences, store, sleepRepository, repository, NoHaptics)
        runBlocking {
            preferences.clearAll()
            database.clearAllTables()
        }
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    @Test
    fun resultAfterSuccessfulRestoreCannotBeDismissedWithoutRestarting() = runBlocking {
        val snapshot = File(context.cacheDir, "vm-test-snapshot.db").apply { delete() }
        insertMarkerAndSnapshot(snapshot)
        database.clearAllTables()

        viewModel.restore(UpdateRestoreViewModel.RestoreOffer(snapshot.name, snapshot), null)
        awaitResultMessage()

        assertThat(viewModel.restartRequired.value).isTrue()
        // The prompt dialog dismisses through this call (outside tap / Back). A result
        // that requires a restart must survive it, so the only way out is Restart (RV-H1).
        viewModel.dismissResult()
        assertThat(viewModel.resultMessage.value).isNotNull()
        Unit
    }

    @Test
    fun encryptedPromptRestoreAdoptsTheEnteredKeyBeforeShowingRestart() = runBlocking {
        val enteredKey = "PROMPT-KEY-0001"
        val snapshot = File(context.cacheDir, "vm-test-snapshot.db.enc").apply { delete() }
        insertMarkerAndEncryptedSnapshot(snapshot, enteredKey)
        database.clearAllTables()
        assertThat(preferences.getBackupPassphrase()).isNull()

        viewModel.restore(
            UpdateRestoreViewModel.RestoreOffer(snapshot.name, snapshot),
            enteredKey
        )
        awaitResultMessage()

        // RV-M5: the result (with its Restart button) is shown only after the entered
        // key has been persisted as the recovery key, so the restart cannot strand
        // future backups in plaintext behind a key nobody stored.
        assertThat(viewModel.restartRequired.value).isTrue()
        assertThat(preferences.getBackupPassphrase()).isEqualTo(enteredKey)
        // Only a verified successful restore deletes the offer file (RV-M3 wiring:
        // flipping shouldDeleteAfterRestore or dropping the delete fails this).
        assertThat(snapshot.exists()).isFalse()
        Unit
    }

    @Test
    fun failedRestoreOfALegacyZipNeverDeletesTheZip() = runBlocking {
        // RV-M3: a restore failure must never delete the offered file.
        val zip = File(context.cacheDir, "somn-export-20260101-000000.zip")
            .apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 9, 9, 9)) }

        viewModel.restore(UpdateRestoreViewModel.RestoreOffer(zip.name, zip), null)
        awaitResultMessage()

        assertThat(viewModel.resultMessage.value).contains("Restore failed")
        assertThat(zip.exists()).isTrue()
        assertThat(preferences.getBackupPassphrase()).isNull()
        Unit
    }

    @Test
    fun promptIsNotOfferedWhenDatabaseHasAlarmsButNoSessions() = runBlocking {
        // The prompt has no safety-copy destination picker, so offering a restore
        // over a database that holds alarms/tags (but no sessions) dead-ends in
        // NeedsSafetyCopyDestination. The offer must be suppressed entirely.
        database.alarmDao().insert(
            dev.vic41148.somn.core.data.database.entity.AlarmEntity(
                hour = 7, minute = 0, label = "alarm only", isEnabled = true
            )
        )
        val dir = File(context.filesDir, "update_backups").apply { mkdirs() }
        File(dir, "somn-preupdate-20261225-120000.db").writeBytes(byteArrayOf(1, 2, 3))

        viewModel.checkForBackup()
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            instrumentation.runOnMainSync { }
            delay(50)
        }
        assertThat(viewModel.offer.value).isNull()
        Unit
    }

    @Test
    fun wrongPassphrase_keepsOfferRetryableAndPromptsForPassphrase() = runBlocking {
        // F-12: typing a wrong passphrase must keep _offer non-null and set needsPassphrase = true.
        val backupDir = File(context.filesDir, "update_backups").apply { mkdirs() }
        val snapshot = File(backupDir, "somn-preupdate-20261225-120000.db.enc").apply { delete() }
        insertMarkerAndEncryptedSnapshot(snapshot, "CORRECT-KEY-1234")
        database.clearAllTables()

        viewModel.checkForBackup()
        withTimeout(10_000) {
            while (viewModel.offer.value == null) {
                instrumentation.runOnMainSync { }
                delay(50)
            }
        }
        val offer = viewModel.offer.value!!
        viewModel.restore(offer, "WRONG-KEY-TYPO")
        awaitResultMessage()

        assertThat(viewModel.offer.value).isNotNull()
        assertThat(viewModel.needsPassphrase.value).isTrue()
        assertThat(viewModel.restartRequired.value).isFalse()

        viewModel.restore(offer, "CORRECT-KEY-1234")
        withTimeout(30_000) {
            while (!viewModel.restartRequired.value) {
                instrumentation.runOnMainSync { }
                delay(50)
            }
        }
        assertThat(viewModel.offer.value).isNull()
        assertThat(snapshot.exists()).isFalse()
        Unit
    }

    @Test
    fun mismatchedStoredPassphrase_promptsUserInsteadOfFailingSilently() = runBlocking {
        // F-12: when stored backup passphrase cannot decrypt an encrypted snapshot, prompt
        // for the snapshot's passphrase so the user can enter it without restarting.
        val snapshot = File(context.cacheDir, "vm-mismatch-key.db.enc").apply { delete() }
        insertMarkerAndEncryptedSnapshot(snapshot, "OLD-BACKUP-KEY-9999")
        database.clearAllTables()
        preferences.updateBackupPassphrase("NEW-DIFFERENT-KEY-0000")

        val offer = UpdateRestoreViewModel.RestoreOffer(snapshot.name, snapshot)
        viewModel.restore(offer, enteredPassphrase = null)
        awaitResultMessage()

        assertThat(viewModel.needsPassphrase.value).isTrue()
        assertThat(viewModel.restartRequired.value).isFalse()
        snapshot.delete()
        Unit
    }

    private suspend fun insertMarkerAndEncryptedSnapshot(snapshot: File, passphrase: String) {
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = markerStart,
                endTimeMillis = markerStart + 28_800_000L,
                sleepDurationMinutes = 465,
                isCompleted = true
            )
        )
        repository.writeEncryptedDatabaseSnapshot(
            snapshot,
            portableCrypto.deriveKek(passphrase.toCharArray())
        )
    }

    private suspend fun insertMarkerAndSnapshot(snapshot: File) {
        snapshot.delete()
        File("${snapshot.path}.writing").delete()
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = markerStart,
                endTimeMillis = markerStart + 28_800_000L,
                sleepDurationMinutes = 465,
                isCompleted = true
            )
        )
        assertThat(repository.writePreUpdateSnapshot(snapshot)).isTrue()
    }

    private suspend fun awaitResultMessage() {
        withTimeout(30_000) {
            while (viewModel.resultMessage.value == null) {
                instrumentation.runOnMainSync { }
                delay(50)
            }
        }
    }

}
