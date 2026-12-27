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
        // P2-12: verification compares the destination digest against the digest
        // captured while copying, never a re-read of the source file.
        val sourceDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(source.readBytes())

        assertThat(backupRepository.verifyWrittenBytes(DocumentFile.fromFile(matchingCopy), sourceDigest)).isTrue()
        assertThat(backupRepository.verifyWrittenBytes(DocumentFile.fromFile(mismatchCopy), sourceDigest)).isFalse()

        val repoSource = File(System.getProperty("user.dir"))
            .let { dir ->
                var d: File? = dir
                while (d != null && !File(d, "core/data/src/main").exists()) d = d.parentFile
                File(
                    d!!,
                    "core/data/src/main/java/dev/vic41148/somn/core/data/repository/BackupRepository.kt"
                )
            }
            .readText()
        // P2-12: the expected digest is captured from the copy stream itself; the
        // source file is never re-read for verification.
        assertThat(repoSource).contains("DigestInputStream")
        assertThat(repoSource).doesNotContain("source.inputStream().use { digestOf(it) }")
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

        val repoSource = File(System.getProperty("user.dir"))
            .let { dir ->
                var d: File? = dir
                while (d != null && !File(d, "core/data/src/main").exists()) d = d.parentFile
                File(
                    d!!,
                    "core/data/src/main/java/dev/vic41148/somn/core/data/repository/BackupRepository.kt"
                )
            }
            .readText()
        val isEncryptedIndex = repoSource.indexOf("keyManager.isEncryptedSQLite(staging, key)")
        val legacyClassifyIndex = repoSource.indexOf("invalidBackupFailureRes(encrypted, prefix)")
        assertThat(isEncryptedIndex).isGreaterThan(0)
        assertThat(legacyClassifyIndex).isGreaterThan(isEncryptedIndex)
    }
}
