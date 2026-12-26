package dev.vic41148.somn.core.data.update

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.haptic.HapticsIntensity
import dev.vic41148.somn.core.domain.haptic.HapticsManager
import dev.vic41148.somn.core.domain.model.StagedRelease
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

/**
 * Regression test for F-36: offline/network failures during update check must preserve any
 * already-staged release instead of clearing it and telling the user they are up to date.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateCheckOfflinePreservesStagedTest {

    private lateinit var context: Context
    private lateinit var preferences: SomnPreferencesRepository

    private object NoopHaptics : HapticsManager {
        override val enabled: Boolean = false
        override val intensity: HapticsIntensity = HapticsIntensity.STANDARD
        override fun tick() = Unit
        override fun confirm() = Unit
        override fun reject() = Unit
        override fun longPress() = Unit
        override fun backgroundComplete(gentle: Boolean) = Unit
        override fun preview() = Unit
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
    }

    private fun runCheck(nextResult: UpdateRepository.UpdateCheckResult): ListenableWorker.Result {
        val fakeRepo = object : UpdateRepository(context) {
            override suspend fun checkForUpdate(): UpdateCheckResult = nextResult
        }
        val res = runBlocking {
            runUpdateCheck(
                updateRepository = fakeRepo,
                preferencesRepository = preferences,
                hapticsManager = NoopHaptics,
                currentVersion = "0.2.4",
                skippedTag = ""
            )
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return res
    }

    @Test
    fun `offline Error preserves staged release while NoUpdate clears it`() = runBlocking {
        val staged = StagedRelease(
            tag = "v9.9.9",
            versionName = "9.9.9",
            notes = "Release notes",
            apkUrl = "https://github.com/Vic-41148/somn/releases/download/v9.9.9/somn.apk",
            sha256 = "abc123",
            atMs = 1_750_000_000_000L
        )
        preferences.updateUpdateStagedRelease(staged)

        val errResult = runCheck(UpdateRepository.UpdateCheckResult.Error("Offline"))
        assertThat(errResult).isEqualTo(ListenableWorker.Result.failure())
        assertThat(preferences.updateStagedRelease.first()).isEqualTo(staged)

        val noUpdateResult = runCheck(UpdateRepository.UpdateCheckResult.NoUpdate)
        assertThat(noUpdateResult).isEqualTo(ListenableWorker.Result.success())
        assertThat(preferences.updateStagedRelease.first().isPresent).isFalse()
    }
}
