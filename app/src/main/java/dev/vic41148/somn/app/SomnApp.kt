package dev.vic41148.somn.app

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import dev.vic41148.somn.app.integration.UpdateIntegration
import dev.vic41148.somn.core.data.backup.LocalBackupWorker
import dev.vic41148.somn.core.data.retention.ClipRetentionWorker
import dev.vic41148.somn.core.notifications.WeeklyReportGenerator
import dev.vic41148.somn.feature.alarm.service.DirectBootAlarmStore
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * F-B9 pt 1: process death mid-restore leaves staging copies behind forever, the
 * cache restore files and the databases-dir importing/restore-temp copies, some of
 * them plaintext. Delete only those shapes, only when older than [maxAgeMs].
 * `*.migrating` belongs to database recovery and the live `.db` files are never
 * touched here. Returns how many files were deleted.
 */
internal fun sweepStaleBackupTemps(
    cacheDir: java.io.File?,
    dbDir: java.io.File?,
    nowMillis: Long,
    maxAgeMs: Long = 3_600_000L
): Int {
    fun sweep(dir: java.io.File?, matches: (String) -> Boolean): Int {
        if (dir == null) return 0
        val cutoff = nowMillis - maxAgeMs
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && matches(file.name) && file.lastModified() < cutoff) {
                runCatching {
                    if (file.delete()) deleted++
                }
            }
        }
        return deleted
    }

    return sweep(cacheDir) { name -> name.startsWith("restore-") && name.endsWith(".db") } +
        sweep(dbDir) { name -> name.endsWith(".importing") || name.endsWith(".restore-tmp") }
}

@HiltAndroidApp
class SomnApp : Application(), Configuration.Provider {
    // All CE-storage dependencies are injected lazily so a Direct Boot process start
    // (LOCKED_BOOT_COMPLETED or an alarm ringing before first unlock) never opens Room,
    // SQLCipher, DataStore, or WorkManager while Credential-Encrypted storage is locked (F-03).
    @Inject
    lateinit var preferencesRepository: Lazy<dev.vic41148.somn.core.data.repository.SomnPreferencesRepository>

    @Inject
    lateinit var workerFactory: Lazy<HiltWorkerFactory>

    @Inject
    lateinit var updateIntegrations: Lazy<Set<@JvmSuppressWildcards UpdateIntegration>>

    @Inject
    lateinit var windDownScheduler: Lazy<dev.vic41148.somn.core.notifications.WindDownReminderScheduler>

    @Inject
    lateinit var alarmRepository: Lazy<dev.vic41148.somn.core.data.repository.AlarmRepository>

    @Inject
    lateinit var alarmScheduler: Lazy<dev.vic41148.somn.core.domain.repository.AlarmScheduler>

    @Inject
    lateinit var healthConnectSync: Lazy<dev.vic41148.somn.core.data.repository.HealthConnectSync>

    @Volatile
    private var unlockedInitialized = false

    override fun onCreate() {
        super.onCreate()
        dev.vic41148.somn.core.data.widget.WidgetRefresher.init(this)
        // Debug-only tripwires: main-thread disk/network IO, leaked closables and
        // cursors, untagged sockets. penaltyLog, never penaltyDeath — a debug
        // watchdog must shout in logcat, not crash the session under test.
        // Release builds never install this: zero behavior or size difference.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build()
            )
        }
        if (DirectBootAlarmStore.isUserUnlocked(this)) {
            initializeUnlockedApp()
        } else {
            val unlockReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (Intent.ACTION_USER_UNLOCKED == intent.action) {
                        runCatching { unregisterReceiver(this) }
                        initializeUnlockedApp()
                    }
                }
            }
            ContextCompat.registerReceiver(
                this,
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    private fun initializeUnlockedApp() {
        synchronized(this) {
            if (unlockedInitialized) return
            unlockedInitialized = true
        }
        // Zero-telemetry crash capture first: nothing leaves the device, the log just waits
        // in app-private storage until the user copies it out of Settings → About.
        dev.vic41148.somn.core.data.diagnostics.CrashLogStore.install(this)
        scheduleWeeklyReport()
        scheduleClipRetention()
        scheduleLocalBackup()
        // Wind-down nudge chain: no-op unless the toggle is on, recovers the
        // next fire after reboot or update without waiting for Settings.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { windDownScheduler.get().schedule() }
        }
        // Re-arm every enabled alarm on each cold start. Scheduling is idempotent
        // (PendingIntent request code = alarm id, FLAG_UPDATE_CURRENT), so this is cheap
        // insurance and it is what makes the restore dialog's promise true: after a DB
        // restore the process restarts into this path with the restored alarm rows, and
        // their triggers now match the restored data instead of whatever the old DB had.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                alarmRepository.get().getEnabledAlarms().forEach { alarmScheduler.get().schedule(it) }
                alarmScheduler.get().rearmPendingSnoozes()
            }
        }
        // F-B9 pt 1: clear restore staging a dead process left behind, once unlocked.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                sweepStaleBackupTemps(
                    cacheDir,
                    getDatabasePath(dev.vic41148.somn.core.data.database.SleepDatabase.DATABASE_NAME)
                        .parentFile,
                    System.currentTimeMillis()
                )
            }
        }
        // One-time upgrade: seal any still-plaintext sensitive prefs (v0.1.2 installs).
        // Fire-and-forget on IO, reads tolerate both forms until it lands.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { preferencesRepository.get().migrateSensitivePrefsToEncrypted() }
        }
        // Channel-scoped integrations (in-app updater scheduling on standalone builds, no-op on
        // store). Called after the base scheduling so we stay independent of app startup order.
        updateIntegrations.get().forEach { it.onAppCreated(this) }
        // PR 2: the database is the Health Connect queue, so every return to the foreground
        // retries whatever earlier completions could not reach (background stops, failed
        // writes). The sync mutex serializes passes; with nothing pending it is one query.
        registerActivityLifecycleCallbacks(ForegroundSyncCallbacks())
    }

    private inner class ForegroundSyncCallbacks : ActivityLifecycleCallbacks {
        private var startedActivities = 0

        override fun onActivityStarted(activity: Activity) {
            if (++startedActivities == 1 && DirectBootAlarmStore.isUserUnlocked(this@SomnApp)) {
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { healthConnectSync.get().syncPending() }
                }
            }
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities--
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory.get())
            .build()

    private fun scheduleWeeklyReport() {
        val now = LocalDateTime.now()
        var nextSunday = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
            .with(LocalTime.of(8, 0))
        if (nextSunday.isBefore(now)) {
            nextSunday = nextSunday.plusWeeks(1)
        }
        val initialDelayMillis = java.time.Duration.between(now, nextSunday).toMillis()

        val request = PeriodicWorkRequestBuilder<WeeklyReportGenerator>(7, TimeUnit.DAYS)
            .setInitialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "weekly_sleep_report",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Prunes expired sleep-talk recordings twice a day. The worker itself re-reads the retention
     * preference on every run, so changing the setting takes effect without rescheduling, hence
     * KEEP rather than UPDATE.
     */
    private fun scheduleClipRetention() {
        val request = PeriodicWorkRequestBuilder<ClipRetentionWorker>(
            ClipRetentionWorker.INTERVAL_HOURS, TimeUnit.HOURS
        ).build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            ClipRetentionWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Flavor-agnostic daily local backup. The worker itself no-ops until the user grants a backup
     * folder, so initial scheduling before onboarding is harmless. KEEP (not UPDATE) because a
     * daily cadence never needs re-derivation.
     */
    private fun scheduleLocalBackup() {
        val request = PeriodicWorkRequestBuilder<LocalBackupWorker>(
            LocalBackupWorker.INTERVAL_HOURS, TimeUnit.HOURS
        ).build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            LocalBackupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
