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

    // Fixed suffix: expected-value lists must name the exact files they built.
    private fun name(install: String, dateTime: LocalDateTime, encrypted: Boolean = true): String {
        val stamp = dateTime.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val base = "somn-backup-$install-$stamp-00000000.db"
        return if (encrypted) "$base.enc" else base
    }

    private var originalTimeZone: java.util.TimeZone? = null

    @org.junit.Before
    fun pinUtc() {
        originalTimeZone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
    }

    @org.junit.After
    fun restoreTimeZone() {
        originalTimeZone?.let { java.util.TimeZone.setDefault(it) }
    }

    private fun instantAt(dateTime: LocalDateTime): Instant =
        dateTime.atZone(java.time.ZoneOffset.UTC).toInstant()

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
    fun prefsNamesCarryTheWritingInstallId() {
        // P2-12: dated prefs copies are install-scoped, so pruning can never remove
        // another install's prefs copy in a shared folder.
        val own = BackupNaming.prefsName(installId, instantAt(today.atTime(8, 0, 0)))
        val foreign = BackupNaming.prefsName(otherInstallId, instantAt(today.atTime(8, 0, 0)))

        assertThat(BackupNaming.isDatedPrefsName(own)).isTrue()
        assertThat(BackupNaming.parsePrefsInstallId(own)).isEqualTo(installId)
        assertThat(BackupNaming.parsePrefsInstallId(foreign)).isEqualTo(otherInstallId)
        assertThat(BackupNaming.parsePrefsInstallId(foreign) == installId).isFalse()

        // The pre-P2-12 install-less dated format and the legacy fixed name parse to
        // null, so neither install will ever prune them.
        assertThat(BackupNaming.isDatedPrefsName("somn_prefs-20261225-080000-abcd1234.preferences_pb"))
            .isFalse()
        assertThat(BackupNaming.parsePrefsInstallId("somn_prefs.preferences_pb")).isNull()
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
    fun backupNamesAreUniqueWithinTheSameInstant() {
        // RV-M4: two backups starting in the same second must never share a name,
        // or the second opens the first's file "wt" and truncates it in place.
        val instant = instantAt(LocalDateTime.of(2026, 12, 25, 8, 0, 0))
        val localNames = (1..100).map { BackupNaming.localName(installId, instant, encrypted = true) }
        assertThat(localNames.toSet()).hasSize(100)
        val nasNames = (1..100).map { BackupNaming.nasSnapshotName(installId, instant) }
        assertThat(nasNames.toSet()).hasSize(100)
        // …and every generated name must still parse for pruning.
        localNames.forEach { name ->
            assertThat(BackupNaming.parseLocalName(name)?.installId).isEqualTo(installId)
        }
        assertThat(BackupNaming.parseLocalName(localNames.first())?.date)
            .isEqualTo(LocalDate.of(2026, 12, 25))
    }

    @Test
    fun nasSnapshotNameCarriesInstallAndDate() {
        val noon = instantAt(LocalDateTime.of(2026, 12, 25, 12, 0, 0))
        // RV-M4: exact equality no longer holds — a random suffix makes each name unique.
        assertThat(BackupNaming.nasSnapshotName(installId, noon))
            .matches("somn-backup-$installId-20261225-120000-[0-9a-f]+\\.db\\.enc")
        assertThat(BackupNaming.nasSnapshotName(otherInstallId, noon))
            .isNotEqualTo(BackupNaming.nasSnapshotName(installId, noon))
        assertThat(BackupNaming.nasSnapshotName(installId, instantAt(today.plusDays(1).atTime(12, 0, 0))))
            .isNotEqualTo(BackupNaming.nasSnapshotName(installId, noon))
    }

    @Test
    fun nasSnapshotNameDiffersBetweenSyncsOnTheSameDay() {
        // A second sync on the same day must not overwrite the first snapshot (F-B2):
        // the name carries the time of day, not only the date.
        val morning = instantAt(LocalDateTime.of(2026, 12, 25, 8, 0, 0))
        val evening = instantAt(LocalDateTime.of(2026, 12, 25, 21, 30, 15))

        assertThat(BackupNaming.nasSnapshotName(installId, evening))
            .matches("somn-backup-$installId-20261225-213015-[0-9a-f]+\\.db\\.enc")
        assertThat(BackupNaming.nasSnapshotName(installId, morning))
            .isNotEqualTo(BackupNaming.nasSnapshotName(installId, evening))
    }
}
