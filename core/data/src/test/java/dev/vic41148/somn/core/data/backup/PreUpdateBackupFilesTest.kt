package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pre-update snapshot naming/selection rules. Only timestamped snapshot files are
 * ever offered for restore or pruned; legacy export zips are never selected here,
 * and the backup file is deleted only after a verified successful restore.
 */
class PreUpdateBackupFilesTest {

    private val older = "somn-preupdate-20261224-080000.db"
    private val newer = "somn-preupdate-20261225-213015.db"
    private val encrypted = "somn-preupdate-20261225-213015.db.enc"
    private val legacyZip = "somn-export-20261225-213015.zip"

    @Test
    fun snapshotNamesAreRecognisedIncludingEncrypted() {
        assertThat(PreUpdateBackupFiles.isSnapshotName(older)).isTrue()
        assertThat(PreUpdateBackupFiles.isSnapshotName(encrypted)).isTrue()
        assertThat(PreUpdateBackupFiles.isSnapshotName(legacyZip)).isFalse()
        assertThat(PreUpdateBackupFiles.isSnapshotName("somn-preupdate-20261225.db.enc.tmp")).isFalse()
        assertThat(PreUpdateBackupFiles.isSnapshotName("sleep_tracker.db")).isFalse()
    }

    @Test
    fun latestSnapshotWinsByTimestampName() {
        assertThat(PreUpdateBackupFiles.latestSnapshotName(listOf(older, newer, legacyZip)))
            .isEqualTo(newer)
        assertThat(PreUpdateBackupFiles.latestSnapshotName(listOf(legacyZip))).isNull()
        assertThat(PreUpdateBackupFiles.latestSnapshotName(emptyList())).isNull()
    }

    @Test
    fun backupFileIsDeletedOnlyAfterASuccessfulRestore() {
        assertThat(PreUpdateBackupFiles.shouldDeleteAfterRestore(restored = true)).isTrue()
        assertThat(PreUpdateBackupFiles.shouldDeleteAfterRestore(restored = false)).isFalse()
    }

    @Test
    fun installVerifiedSnapshotPrunesOldOnlyAfterVerifyPasses() {
        val dir = java.nio.file.Files.createTempDirectory("somn-preupdate-test").toFile()
        try {
            val existing = java.io.File(dir, older).apply { writeText("old-good") }
            val source = java.io.File(dir, "live.db").apply { writeText("new-good") }

            var threw = false
            try {
                PreUpdateBackupFiles.installVerifiedSnapshot(dir, source, newer) { false }
            } catch (_: java.io.IOException) {
                threw = true
            }
            assertThat(threw).isTrue()
            assertThat(existing.exists()).isTrue()
            assertThat(java.io.File(dir, newer).exists()).isFalse()

            val installed = PreUpdateBackupFiles.installVerifiedSnapshot(dir, source, newer) { true }
            assertThat(installed.readText()).isEqualTo("new-good")
            assertThat(existing.exists()).isFalse()
        } finally {
            dir.deleteRecursively()
        }
    }
}
