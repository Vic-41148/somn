package dev.vic41148.somn.core.data.repository

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.BackupStatus
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.12: the persisted last-backup status survives a round-trip through DataStore
 * as one snapshot, and a fresh install reads back as "never backed up" rather
 * than stale values from another install sharing the test process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupStatusPersistenceTest {

    private lateinit var preferences: SomnPreferencesRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
    }

    @Test
    fun freshInstallReadsBackEmptyStatus() = runBlocking {
        runCatching { preferences.clearAll() }

        assertThat(preferences.getBackupStatus()).isEqualTo(BackupStatus())
        assertThat(preferences.lastBackupSuccessMillis.first()).isNull()
        assertThat(preferences.lastBackupError.first()).isNull()
        assertThat(preferences.consecutiveBackupFailures.first()).isEqualTo(0)
        Unit
    }

    @Test
    fun recordedStatusRoundTripsAndClears() = runBlocking {
        val status = BackupStatus(
            lastSuccessMillis = 1_767_225_600_000L,
            lastError = "folder not writable",
            consecutiveFailures = 3,
            lastFailureAlertMillis = 1_767_225_600_000L
        )

        preferences.recordBackupStatus(status)

        assertThat(preferences.getBackupStatus()).isEqualTo(status)
        assertThat(preferences.lastBackupSuccessMillis.first())
            .isEqualTo(1_767_225_600_000L)
        assertThat(preferences.lastBackupError.first()).isEqualTo("folder not writable")
        assertThat(preferences.consecutiveBackupFailures.first()).isEqualTo(3)

        preferences.recordBackupStatus(BackupStatus(lastSuccessMillis = 42L))

        assertThat(preferences.getBackupStatus())
            .isEqualTo(BackupStatus(lastSuccessMillis = 42L))
        Unit
    }
}
