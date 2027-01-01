package dev.vic41148.somn.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StaleBackupTempSweepTest {

    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val createdDirs = mutableListOf<File>()

    private fun tempDir(): File = Files.createTempDirectory("sweep-test").toFile().also {
        createdDirs += it
    }

    @After
    fun tearDown() {
        createdDirs.forEach { it.deleteRecursively() }
        createdDirs.clear()
    }

    private fun fileIn(dir: File, name: String, ageMs: Long): File =
        File(dir, name).apply {
            writeText("x")
            assertTrue(setLastModified(now - ageMs))
        }

    @Test
    fun oldRestoreStagingInCacheIsDeletedFreshOneIsKept() {
        val cache = tempDir()
        val stale = fileIn(cache, "restore-111.db", ageMs = 2 * hour)
        val fresh = fileIn(cache, "restore-222.db", ageMs = 30 * 60_000L)
        val boundary = fileIn(cache, "restore-333.db", ageMs = hour)
        val other = fileIn(cache, "verify-444.db", ageMs = 3 * hour)

        val deleted = sweepStaleBackupTemps(cache, tempDir(), now)

        assertEquals(1, deleted)
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        assertTrue(boundary.exists())
        assertTrue(other.exists())
    }

    @Test
    fun oldImportingAndRestoreTmpInDbDirAreDeleted() {
        val dbDir = tempDir()
        val importing = fileIn(dbDir, "sleep_tracker.db.importing", ageMs = 2 * hour)
        val restoreTmp = fileIn(dbDir, "sleep_tracker.db.restore-tmp", ageMs = 5 * hour)
        val freshImporting = fileIn(dbDir, "other.importing", ageMs = 10 * 60_000L)

        val deleted = sweepStaleBackupTemps(tempDir(), dbDir, now)

        assertEquals(2, deleted)
        assertFalse(importing.exists())
        assertFalse(restoreTmp.exists())
        assertTrue(freshImporting.exists())
    }

    @Test
    fun migratingAndLiveDatabaseFilesAreNeverTouched() {
        val dbDir = tempDir()
        val migrating = fileIn(dbDir, "sleep_tracker.db.migrating", ageMs = 24 * hour)
        val live = fileIn(dbDir, "sleep_tracker.db", ageMs = 24 * hour)
        val prefs = fileIn(dbDir, "somn_prefs.preferences_pb", ageMs = 24 * hour)

        val deleted = sweepStaleBackupTemps(tempDir(), dbDir, now)

        assertEquals(0, deleted)
        assertTrue(migrating.exists())
        assertTrue(live.exists())
        assertTrue(prefs.exists())
    }

    @Test
    fun missingDirectoriesAreANoOp() {
        val missing = File(tempDir(), "does-not-exist").apply { delete() }

        assertEquals(0, sweepStaleBackupTemps(missing, missing, now))
        assertEquals(0, sweepStaleBackupTemps(null, null, now))
    }
}
