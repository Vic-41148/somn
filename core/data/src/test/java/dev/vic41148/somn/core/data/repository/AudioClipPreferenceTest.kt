package dev.vic41148.somn.core.data.repository

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Master audio-clip opt-in preference: off by default so a fresh install (and
 * existing users on upgrade, who have no stored value) save no WAV clips.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioClipPreferenceTest {

    private lateinit var preferences: SomnPreferencesRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        runBlocking { preferences.clearAll() }
    }

    @Test
    fun saveAudioClipsDefaultsToFalse() = runBlocking {
        assertThat(preferences.saveAudioClips.first()).isFalse()
        Unit
    }

    @Test
    fun saveAudioClipsTogglePersists() = runBlocking {
        preferences.updateSaveAudioClips(true)
        assertThat(preferences.saveAudioClips.first()).isTrue()

        preferences.updateSaveAudioClips(false)
        assertThat(preferences.saveAudioClips.first()).isFalse()
        Unit
    }
}
