package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 5.3: multi-version backup schema compatibility (v0..v18 against current v15)
 * and multi-install isolation/retention rules for [BackupNaming].
 */
class BackupSchemaCompatibilityTest {

    private val required = RestoreSchemaValidator.REQUIRED_TABLES

    @Test
    fun exhaustiveSchemaVersionMatrixAgainstCurrentV15() {
        val current = 15
        for (version in 0..18) {
            val result = RestoreSchemaValidator.validate(version, required, current)
            when {
                version < 2 -> assertThat(result).isEqualTo(RestoreSchemaValidator.Rejection.TOO_OLD)
                version <= current -> assertThat(result).isNull()
                else -> assertThat(result).isEqualTo(RestoreSchemaValidator.Rejection.TOO_NEW)
            }
        }
    }

    @Test
    fun everyRequiredTableIsIndividuallyEnforced() {
        assertThat(required).isNotEmpty()
        for (table in required) {
            assertThat(
                RestoreSchemaValidator.validate(15, required - table, currentVersion = 15)
            ).isEqualTo(RestoreSchemaValidator.Rejection.MISSING_TABLES)
        }
    }

    @Test
    fun retentionNeverPrunesLegacyOrOtherInstallBackups() {
        val mine = "aaaa1111"
        val other = "bbbb2222"
        val today = LocalDate.of(2026, 12, 27)
        val day1 = Instant.parse("2026-12-27T07:00:00Z")
        val day2 = Instant.parse("2026-12-26T07:00:00Z")
        val old1 = Instant.parse("2026-12-10T07:00:00Z")
        val old2 = Instant.parse("2026-12-09T07:00:00Z")

        val myToday = BackupNaming.localName(mine, day1, encrypted = true)
        val myYesterday = BackupNaming.localName(mine, day2, encrypted = true)
        val myOld1 = BackupNaming.localName(mine, old1, encrypted = true)
        val myOld2 = BackupNaming.localName(mine, old2, encrypted = true)
        val otherOld = BackupNaming.localName(other, old2, encrypted = true)
        val legacyPlain = "sleep_tracker.db"
        val legacyEnc = "sleep_tracker.db.enc"

        val allNames = listOf(myToday, myYesterday, myOld1, myOld2, otherOld, legacyPlain, legacyEnc)
        val toDelete = BackupNaming.selectPrunable(
            names = allNames,
            installId = mine,
            today = today,
            keepDays = 7
        ).toSet()

        // Legacy and foreign-install files must NEVER be selected for pruning.
        assertThat(toDelete).doesNotContain(legacyPlain)
        assertThat(toDelete).doesNotContain(legacyEnc)
        assertThat(toDelete).doesNotContain(otherOld)
        // Recent own backups stay; old own backups beyond keepDays prune cleanly.
        assertThat(toDelete).doesNotContain(myToday)
        assertThat(toDelete).doesNotContain(myYesterday)
        assertThat(toDelete).contains(myOld1)
        assertThat(toDelete).contains(myOld2)
    }

    @Test
    fun nasSnapshotNamesStayUniqueAcrossSameDaySyncsAndInstalls() {
        val t1 = Instant.parse("2026-12-27T06:00:00Z")
        val t2 = Instant.parse("2026-12-27T18:00:00Z")
        val n1 = BackupNaming.nasSnapshotName("instaaaa", t1)
        val n2 = BackupNaming.nasSnapshotName("instaaaa", t2)
        val nOther = BackupNaming.nasSnapshotName("instbbbb", t1)

        assertThat(n1).isNotEqualTo(n2)
        assertThat(n1).isNotEqualTo(nOther)
        assertThat(n1).contains("instaaaa")
        assertThat(nOther).contains("instbbbb")
        assertThat(n1).startsWith("somn-backup-")
        assertThat(t1.atZone(ZoneOffset.UTC).toLocalDate().toString()).isEqualTo("2026-12-27")
    }
}
