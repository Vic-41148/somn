package dev.vic41148.somn.core.data.backup

/**
 * Pure schema gate for restore candidates (F-R3).
 *
 * A backup whose `user_version` is higher than this build's schema would be accepted
 * by file checks and then crash Room on every launch. Versions 0 and 1 are refused
 * too: opening them takes Room's destructive migration path, which would wipe the
 * restored data. Only the tables present since schema v2 are required, so a genuine
 * v2 backup still restores; a zero-table file (which an allowlist-only check passes
 * vacuously) is refused.
 */
internal object RestoreSchemaValidator {

    /** Tables present in every supported schema, v2 onward. */
    val REQUIRED_TABLES: Set<String> = setOf(
        "sleep_sessions", "sleep_epochs", "alarms", "tags", "session_tags", "user_profile"
    )

    enum class Rejection { TOO_NEW, TOO_OLD, MISSING_TABLES }

    /** Null when a backup at [userVersion] holding [tables] may replace the live database. */
    fun validate(userVersion: Int, tables: Set<String>, currentVersion: Int): Rejection? = when {
        userVersion > currentVersion -> Rejection.TOO_NEW
        userVersion < LOWEST_SUPPORTED_VERSION -> Rejection.TOO_OLD
        !tables.containsAll(REQUIRED_TABLES) -> Rejection.MISSING_TABLES
        else -> null
    }

    private const val LOWEST_SUPPORTED_VERSION = 2
}
