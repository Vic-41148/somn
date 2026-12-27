package dev.vic41148.somn.core.data.backup

import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * File names for local (SAF folder) and NAS database backups.
 *
 * Every name carries the install ID that wrote it, a timestamp, and a random suffix
 * (RV-M4), so a fresh install pointed at an old backup folder writes new files
 * instead of overwriting history, two backups starting in the same second never
 * share a name (and can therefore never open each other's file "wt"), and retention
 * only ever prunes files this install wrote. Legacy names (`sleep_tracker.db`,
 * `sleep_tracker.db.enc`, the fixed-name prefs copy) never match the patterns here
 * and are therefore never written, pruned, or deleted by current code.
 */
internal object BackupNaming {

    /** Days of local backups kept: the newest file per day for this many days. */
    const val KEEP_DAYS = 7

    private val timestampFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

    private val localNameRegex =
        Regex("""^somn-backup-([0-9a-f]+)-(\d{8})-(\d{6})-([0-9a-f]+)\.db(\.enc)?$""")

    private val datedPrefsRegex =
        Regex("""^somn_prefs-([0-9a-f]+)-\d{8}-\d{6}-[0-9a-f]+\.preferences_pb$""")

    private val secureRandom = SecureRandom()

    /** Random suffix making every generated name unique, even within one second. */
    fun uniqueSuffix(): String {
        val bytes = ByteArray(4)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** `somn-backup-<installId>-<yyyyMMdd-HHmmss>-<unique>.db[.enc]` for [instant] in the local zone. */
    fun localName(installId: String, instant: Instant, encrypted: Boolean): String {
        val local = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
        val base = "somn-backup-$installId-${local.format(timestampFormat)}-${uniqueSuffix()}.db"
        return if (encrypted) "$base.enc" else base
    }

    /**
     * NAS snapshot base name for one sync of one install:
     * `somn-backup-<installId>-<yyyyMMdd-HHmmss>-<unique>.db.enc`. Even a second sync
     * in the same second writes a new object instead of overwriting the first one;
     * other installs survive by their install ID (F-B2).
     */
    fun nasSnapshotName(installId: String, instant: Instant): String {
        val local = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
        return "somn-backup-$installId-${local.format(timestampFormat)}-${uniqueSuffix()}.db.enc"
    }

    /**
     * Dated prefs-copy name for one backup run of one install:
     * `somn_prefs-<installId>-<yyyyMMdd-HHmmss>-<unique>.preferences_pb`. Carrying the
     * install ID means pruning only ever removes copies this install wrote — never
     * another install sharing the folder (P2-12). Older install-less dated names do
     * not match [datedPrefsRegex] and are conservatively left alone forever.
     */
    fun prefsName(installId: String, instant: Instant): String {
        val local = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
        return "somn_prefs-$installId-${local.format(timestampFormat)}-${uniqueSuffix()}.preferences_pb"
    }

    fun isDatedPrefsName(name: String): Boolean = datedPrefsRegex.matches(name)

    /** The install that wrote a dated prefs copy, or null for legacy/foreign names. */
    fun parsePrefsInstallId(name: String): String? =
        datedPrefsRegex.matchEntire(name)?.groupValues?.getOrNull(1)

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
