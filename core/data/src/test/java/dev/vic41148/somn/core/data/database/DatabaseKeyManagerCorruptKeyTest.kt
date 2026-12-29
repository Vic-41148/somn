package dev.vic41148.somn.core.data.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DatabaseKeyManagerCorruptKeyTest {

    private lateinit var context: Context
    private lateinit var keyFile: File
    private lateinit var dbFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        keyFile = File(context.filesDir, "db_key.bin")
        dbFile = context.getDatabasePath(SleepDatabase.DATABASE_NAME)
        dbFile.parentFile?.mkdirs()
    }

    @After
    fun tearDown() {
        keyFile.delete()
        dbFile.delete()
    }

    @Test
    fun truncatedKeyFile_failsDescriptivelyAndLeavesKeyAndDbUntouched() {
        val corruptKeyBytes = byteArrayOf(12, 1, 2, 3)
        val originalDbBytes = "encrypted-db-sentinel-bytes".toByteArray()
        keyFile.writeBytes(corruptKeyBytes)
        dbFile.writeBytes(originalDbBytes)

        val manager = DatabaseKeyManager(context, EncryptionUtils()).apply {
            nativeLoader = {}
        }

        val ex = assertThrows(IllegalStateException::class.java) {
            manager.getOrCreatePassphrase()
        }
        assertThat(ex.message).contains("corrupt or truncated")
        assertThat(ex.message).contains("left untouched")
        assertThat(keyFile.readBytes()).isEqualTo(corruptKeyBytes)
        assertThat(dbFile.readBytes()).isEqualTo(originalDbBytes)
    }

    @Test
    fun emptyKeyFile_failsDescriptivelyAndLeavesKeyAndDbUntouched() {
        val originalDbBytes = "encrypted-db-sentinel-empty".toByteArray()
        keyFile.writeBytes(ByteArray(0))
        dbFile.writeBytes(originalDbBytes)

        val manager = DatabaseKeyManager(context, EncryptionUtils()).apply {
            nativeLoader = {}
        }

        val ex = assertThrows(IllegalStateException::class.java) {
            manager.getOrCreatePassphrase()
        }
        assertThat(ex.message).contains("corrupt or truncated")
        assertThat(ex.message).contains("left untouched")
        assertThat(keyFile.exists()).isTrue()
        assertThat(keyFile.readBytes()).isEmpty()
        assertThat(dbFile.readBytes()).isEqualTo(originalDbBytes)
    }
}
