package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class BackupNamingTest {

    private val installId = "0123456789abcdef0123456789abcdef"
    private val otherInstallId = "fedcba9876543210fedcba9876543210"
    private val today = LocalDate.of(2026, 12, 25)

    private fun name(install: String, dateTime: LocalDateTime, encrypted: Boolean = true): String =
        BackupNaming.localName(
            install,
            instantAt(dateTime),
            encrypted
        )

    private fun instantAt(dateTime: LocalDateTime): Instant =
        dateTime.atZone(ZoneId.systemDefault()).toInstant()

    @Test
    fun localNameRoundTripsThroughTheParser() {
        val parsed = BackupNaming.parseLocalName(
            name(installId, LocalDateTime.of(2026, 12, 25, 8, 30, 5), encrypted = false)
        )

        assertThat(parsed?.installId).isEqualTo(installId)
        assertThat(parsed?.date).isEqualTo(today)
        assertThat(parsed?.timestamp).isEqualTo("20261225-083005")
    }

    @Test
    fun legacyAndForeignNamesAreNeverPruned() {
        val names = listOf(
            // Legacy single-file names from before per-install naming.
            "sleep_tracker.db",
            "sleep_tracker.db.enc",
            "somn-pre-restore-20261224-090000.db.enc",
            "somn_prefs.preferences_pb",
            // Another install's backups in the same folder.
            name(otherInstallId, LocalDateTime.of(2020, 1, 1, 0, 0, 0)),
            name(otherInstallId, today.atTime(1, 0, 0))
        )

        assertThat(BackupNaming.selectPrunable(names, installId, today)).isEmpty()
    }

    @Test
    fun onlyTheNewestFilePerDaySurvivesWithinTheWindow() {
        val names = listOf(
            name(installId, today.atTime(6, 0, 0)),
            name(installId, today.atTime(7, 30, 0)),
            name(installId, today.atTime(9, 15, 0)),
            name(installId, today.minusDays(1).atTime(8, 0, 0))
        )

        val prunable = BackupNaming.selectPrunable(names, installId, today)

        // Four callers in one morning must not fill the quota and rotate out older days:
        // same-day extras go, yesterday's only file stays.
        assertThat(prunable).containsExactly(
            name(installId, today.atTime(6, 0, 0)),
            name(installId, today.atTime(7, 30, 0))
        )
    }

    @Test
    fun daysOlderThanTheWindowArePruned() {
        val names = (0..9).map { daysAgo ->
            name(installId, today.minusDays(daysAgo.toLong()).atTime(8, 0, 0))
        }

        val prunable = BackupNaming.selectPrunable(names, installId, today, keepDays = 7)

        assertThat(prunable).containsExactly(
            name(installId, today.minusDays(7).atTime(8, 0, 0)),
            name(installId, today.minusDays(8).atTime(8, 0, 0)),
            name(installId, today.minusDays(9).atTime(8, 0, 0))
        )
    }

    @Test
    fun nasSnapshotNameCarriesInstallAndDate() {
        assertThat(BackupNaming.nasSnapshotName(installId, today))
            .isEqualTo("somn-backup-$installId-20261225.db.enc")
        assertThat(BackupNaming.nasSnapshotName(otherInstallId, today))
            .isNotEqualTo(BackupNaming.nasSnapshotName(installId, today))
        assertThat(BackupNaming.nasSnapshotName(installId, today.plusDays(1)))
            .isNotEqualTo(BackupNaming.nasSnapshotName(installId, today))
    }
}
