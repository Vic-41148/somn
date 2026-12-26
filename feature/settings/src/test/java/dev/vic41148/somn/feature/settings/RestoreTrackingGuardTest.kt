package dev.vic41148.somn.feature.settings

import dev.vic41148.somn.feature.tracking.service.TrackingState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.10: restore replaces the database file and closes Room, so it must refuse to run
 * while sleep tracking could still be writing epochs. The guard is checked before
 * [dev.vic41148.somn.core.data.repository.BackupRepository.restoreDatabase] is invoked,
 * and a refusal leaves the live database untouched.
 */
class RestoreTrackingGuardTest {

    @Test
    fun idleTrackingDoesNotBlockRestore() {
        assertFalse(restoreBlockedByTracking(TrackingState.IDLE))
    }

    @Test
    fun activeTrackingBlocksRestore() {
        assertTrue(restoreBlockedByTracking(TrackingState.TRACKING))
    }

    @Test
    fun pausedTrackingBlocksRestore() {
        assertTrue(restoreBlockedByTracking(TrackingState.PAUSED))
    }

    @Test
    fun restoreDatabaseChecksTheGuardBeforeCallingTheRepository() {
        var dir: File? = File(System.getProperty("user.dir"))
        var source: String? = null
        while (dir != null && source == null) {
            val candidate = File(
                dir,
                "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/SettingsViewModel.kt"
            )
            if (candidate.exists()) source = candidate.readText()
            dir = dir.parentFile
        }
        assertNotNull("SettingsViewModel.kt not found walking up from user.dir", source)
        val fn = source!!.substringAfter("fun restoreDatabase(")
        val guardAt = fn.indexOf("restoreBlockedByTracking(")
        val repoAt = fn.indexOf("backupRepository.restoreDatabase(")
        assertTrue("tracking guard not found in restoreDatabase", guardAt >= 0)
        assertTrue("repository restore not found in restoreDatabase", repoAt >= 0)
        assertTrue(
            "restore must check the tracking guard before the repository closes Room",
            guardAt < repoAt
        )
    }
}
