package dev.vic41148.somn.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.R
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupVerificationAndPrefixTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var backupRepository: BackupRepository
    private lateinit var tempDir: File

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        tempDir = File(context.cacheDir, "backup_verify_${System.nanoTime()}").apply { mkdirs() }
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        backupRepository = BackupRepository(
            context = context,
            preferencesRepository = SomnPreferencesRepository(context, encryption),
            database = database,
            portableCrypto = PortableCrypto(),
            keyManager = DatabaseKeyManager(context, encryption),
            alarmScheduler = NoopScheduler
        )
    }

    @After
    fun tearDown() {
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun verifyWrittenBytes_closesSourceStreamAndDetectsMatchesAndMismatches() {
        val source = File(tempDir, "source.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val matchingCopy = File(tempDir, "match.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val mismatchCopy = File(tempDir, "mismatch.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 9)) }
        val truncatedCopy = File(tempDir, "truncated.bin").apply { writeBytes(byteArrayOf(1, 2)) }
        val emptyCopy = File(tempDir, "empty.bin").apply { writeBytes(byteArrayOf()) }
        val sourceDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(source.readBytes())

        assertThat(backupRepository.verifyWrittenBytes(DocumentFile.fromFile(matchingCopy), sourceDigest)).isTrue()
        assertThat(backupRepository.verifyWrittenBytes(DocumentFile.fromFile(mismatchCopy), sourceDigest)).isFalse()
        assertThat(backupRepository.verifyWrittenBytes(DocumentFile.fromFile(truncatedCopy), sourceDigest)).isFalse()
        assertThat(backupRepository.verifyWrittenBytes(DocumentFile.fromFile(emptyCopy), sourceDigest)).isFalse()
    }

    @Test
    fun invalidBackupFailureRes_classifiesLegacyKeystoreOnlyAfterValidationFails() {
        // Legacy Keystore prefix (0x0C) must only fail with legacy error after validation, never before staging.
        assertThat(
            backupRepository.invalidBackupFailureRes(encrypted = false, prefix = byteArrayOf(0x0C, 1, 2))
        ).isEqualTo(R.string.backup_legacy_device_key)
        assertThat(
            backupRepository.invalidBackupFailureRes(encrypted = false, prefix = byteArrayOf(0x0D, 1, 2))
        ).isEqualTo(R.string.backup_invalid)
        assertThat(
            backupRepository.invalidBackupFailureRes(encrypted = true, prefix = byteArrayOf(0x0C, 1, 2))
        ).isEqualTo(R.string.backup_invalid)
    }

    @Test
    fun restoreDatabase_rejectsCorruptEncryptedBackupWithoutModifyingLiveDb() = runBlocking {
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE IF NOT EXISTS sentinel (id INTEGER PRIMARY KEY)")
        db.execSQL("INSERT INTO sentinel VALUES (77)")

        val crypto = PortableCrypto()
        val kek = crypto.deriveKek("correct-key-123".toCharArray())
        val encBytes = crypto.encrypt("SQLite format 3\u0000stub".toByteArray(), kek)
        encBytes[encBytes.lastIndex] = (encBytes[encBytes.lastIndex].toInt() xor 0xFF).toByte()
        val encFile = File(tempDir, "backup.somn.enc").apply { writeBytes(encBytes) }

        val result = backupRepository.restoreDatabase(Uri.fromFile(encFile), "correct-key-123")
        assertThat(result).isInstanceOf(BackupRepository.RestoreResult.Failure::class.java)
        assertThat((result as BackupRepository.RestoreResult.Failure).databaseClosed).isFalse()

        val count = db.query("SELECT COUNT(*) FROM sentinel").use {
            it.moveToFirst()
            it.getInt(0)
        }
        assertThat(count).isEqualTo(1)
    }
}
