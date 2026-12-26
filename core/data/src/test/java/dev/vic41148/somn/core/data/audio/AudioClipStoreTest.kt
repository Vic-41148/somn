package dev.vic41148.somn.core.data.audio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioClipStoreTest {

    private lateinit var context: Context
    private lateinit var store: AudioClipStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.cacheDir.listFiles { f -> f.name.startsWith("play_") }?.forEach { it.delete() }
        store = AudioClipStore(context, EncryptionUtils())
    }

    @After
    fun tearDown() {
        context.cacheDir.listFiles { f -> f.name.startsWith("play_") }?.forEach { it.delete() }
    }

    @Test
    fun playableCopy_missingEncryptedFileCreatesNoOrphanTempFile() {
        val missing = File(context.cacheDir, "does_not_exist.enc")

        val resolved = store.playableCopy(missing.absolutePath)

        assertThat(resolved.exists()).isFalse()
        assertThat(context.cacheDir.listFiles { f -> f.name.startsWith("play_") }.orEmpty()).isEmpty()
    }

    @Test
    fun playableCopy_corruptEncryptedFileDeletesTempFileOnFailure() {
        val corrupt = File(context.cacheDir, "corrupt.enc").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val failed = runCatching { store.playableCopy(corrupt.absolutePath) }.exceptionOrNull()

        assertThat(failed).isNotNull()
        assertThat(context.cacheDir.listFiles { f -> f.name.startsWith("play_") }.orEmpty()).isEmpty()
        corrupt.delete()
    }
}
