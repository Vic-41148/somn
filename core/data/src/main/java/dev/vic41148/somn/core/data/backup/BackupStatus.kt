package dev.vic41148.somn.core.data.backup

/**
 * Persisted snapshot of the most recent automatic-backup story (1.12/F-B5):
 * when the last good backup landed, why the last attempt failed, and how many
 * failures ran in a row. Kept in DataStore by SomnPreferencesRepository and
 * surfaced on the Data Export & Backup screen; workers failing silently is how
 * a revoked backup folder stayed invisible for weeks.
 */
data class BackupStatus(
    val lastSuccessMillis: Long? = null,
    val lastError: String? = null,
    val consecutiveFailures: Int = 0,
    val lastFailureAlertMillis: Long? = null
)

/** The outcome that moves [BackupStatus] forward. Skipped covers empty/no-target. */
sealed interface BackupOutcome {
    data object Success : BackupOutcome
    data object Skipped : BackupOutcome
    data class Failure(val message: String) : BackupOutcome
}

/** Consecutive failures before the user gets a notification. */
const val BACKUP_FAILURE_ALERT_THRESHOLD = 3

/** At most one repeated-failure notification per interval, however often backups run. */
const val BACKUP_FAILURE_ALERT_INTERVAL_MILLIS: Long = 24L * 60 * 60 * 1000

/**
 * Pure transition applied by BackupRepository.performSilentBackup, the single
 * choke point every automatic caller funnels through. A success resets the
 * streak and re-arms the alert; skipped (nothing to write, or no folder chosen)
 * leaves the status untouched so a fresh install does not look like a failure
 * streak; a failure increments and, from the third in a row, asks for one alert
 * per [BACKUP_FAILURE_ALERT_INTERVAL_MILLIS]. Returns the next status paired
 * with whether the alert should fire now.
 */
fun nextBackupStatus(
    current: BackupStatus,
    outcome: BackupOutcome,
    nowMillis: Long
): Pair<BackupStatus, Boolean> = when (outcome) {
    BackupOutcome.Success ->
        BackupStatus(lastSuccessMillis = nowMillis) to false
    BackupOutcome.Skipped ->
        current to false
    is BackupOutcome.Failure -> {
        val failures = current.consecutiveFailures + 1
        val lastAlert = current.lastFailureAlertMillis
        val shouldAlert = failures >= BACKUP_FAILURE_ALERT_THRESHOLD &&
            (lastAlert == null || nowMillis - lastAlert >= BACKUP_FAILURE_ALERT_INTERVAL_MILLIS)
        current.copy(
            lastError = outcome.message,
            consecutiveFailures = failures,
            lastFailureAlertMillis = if (shouldAlert) nowMillis else lastAlert
        ) to shouldAlert
    }
}

/**
 * Posts the repeated-failure notification. Defined in core:data so the writer
 * side stays free of the notifications module (which depends on core:data);
 * core:notifications binds the real implementation. The default does nothing,
 * which keeps every manually-constructed BackupRepository in tests working.
 */
fun interface BackupFailureNotifier {
    fun onRepeatedBackupFailures(consecutiveFailures: Int)

    companion object {
        val NONE: BackupFailureNotifier = BackupFailureNotifier {}
    }
}

/**
 * True while sleep tracking is recording. Defined in core:data so the restore path
 * can refuse to close Room under an active writer (epochs/clips landing mid-swap)
 * without core:data depending on the tracking feature module; the app binds the
 * real implementation from `SleepTrackingService.trackingState`. The default never
 * blocks, which keeps every manually-constructed BackupRepository in tests working.
 */
fun interface TrackingActivePredicate {
    fun isActive(): Boolean

    companion object {
        val NEVER: TrackingActivePredicate = TrackingActivePredicate { false }
    }
}
