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
}
