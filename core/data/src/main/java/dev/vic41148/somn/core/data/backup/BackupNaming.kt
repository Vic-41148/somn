package dev.vic41148.somn.core.data.backup

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * File names for local (SAF folder) and NAS database backups.
 *
 * Every name carries the install ID that wrote it plus a timestamp, so a fresh install
 * pointed at an old backup folder writes new files instead of overwriting history, and
 * retention only ever prunes files this install wrote. Legacy names
 * (`sleep_tracker.db`, `sleep_tracker.db.enc`) never match the patterns here and are
 * therefore never written, pruned, or deleted by current code.
 */
internal object BackupNaming {

    /** Days of local backups kept: the newest file per day for this many days. */
    const val KEEP_DAYS = 7

    private val timestampFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

    private val localNameRegex =
        Regex("""^somn-backup-([0-9a-f]+)-(\d{8})-(\d{6})\.db(\.enc)?$""")

    /** `somn-backup-<installId>-<yyyyMMdd-HHmmss>.db[.enc]` for [instant] in the local zone. */
    fun localName(installId: String, instant: Instant, encrypted: Boolean): String {
        val local = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
        val base = "somn-backup-$installId-${local.format(timestampFormat)}.db"
        return if (encrypted) "$base.enc" else base
    }

    /**
     * NAS snapshot base name for one sync of one install:
     * `somn-backup-<installId>-<yyyyMMdd-HHmmss>.db.enc`. The time of day is part of the
     * name, so a second sync on the same day writes a new object instead of overwriting
     * the first snapshot; other installs survive by their install ID (F-B2).
     */
    fun nasSnapshotName(installId: String, instant: Instant): String {
        val local = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
        return "somn-backup-$installId-${local.format(timestampFormat)}.db.enc"
    }

    data class Parsed(val installId: String, val date: LocalDate, val timestamp: String)

    /** Parses a local backup name, or null for anything this scheme did not write. */
    fun parseLocalName(name: String): Parsed? {
        val match = localNameRegex.matchEntire(name) ?: return null
        val (installId, dateText, timeText) = match.destructured
        val date = runCatching { LocalDate.parse(dateText, dateFormat) }.getOrNull() ?: return null
        return Parsed(installId, date, "$dateText-$timeText")
    }

    /**
     * Names this install may delete: everything it wrote except the newest file per day
     * for the last [keepDays] days (by [today]). Foreign installs and legacy files are
     * never returned. Callers must not prune on an empty-database run.
     */
    fun selectPrunable(
        names: Collection<String>,
        installId: String,
        today: LocalDate,
        keepDays: Int = KEEP_DAYS
    ): List<String> {
        val own = names.mapNotNull { name -> parseLocalName(name)?.let { name to it } }
            .filter { (_, parsed) -> parsed.installId == installId }
        if (own.isEmpty()) return emptyList()

        val newestPerDay = own.groupBy { (_, parsed) -> parsed.date }
            .values
            .map { day -> day.maxByOrNull { (_, parsed) -> parsed.timestamp }!! }
            .toSet()
        val cutoff = today.minusDays((keepDays - 1).toLong())

        return own.filter { (name, parsed) ->
            name !in newestPerDay.map { it.first }.toSet() || parsed.date.isBefore(cutoff)
        }.map { it.first }
    }
}
