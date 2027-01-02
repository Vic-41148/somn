package dev.vic41148.somn.core.notifications

import android.content.Context
import android.text.format.DateFormat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.usecase.medianBedtimeMinutes
import dev.vic41148.somn.core.ui.localization.formatClock
import dev.vic41148.somn.core.ui.localization.resolve24h
import dev.vic41148.somn.core.ui.localization.withAppLocale
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

/**
 * Fires the wind-down nudge, then chains the next night. Copy carries no
 * score, no streak, no verdict (spec §6.6 ban list): just the usual bedtime
 * when one is revealed, or a plain invitation when it is not. Rest Mode
 * nights get no nudge, sick nights should not be optimized.
 */
@HiltWorker
class WindDownReminderWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val sleepRepository: SleepRepository,
    private val preferencesRepository: SomnPreferencesRepository,
    private val notificationEngine: NotificationEngine,
    private val scheduler: WindDownReminderScheduler
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val enabled = preferencesRepository.windDownReminder.first()
            val inRestMode = preferencesRepository.restModeSince.first() != null
            if (enabled && !inRestMode) {
                val zone = ZoneId.systemDefault()
                val bedtimes = sleepRepository.getRecentMainSleepSessions(14)
                    .filter { it.isCompleted }
                    .map {
                        val wall = Instant.ofEpochMilli(it.startTimeMillis).atZone(zone).toLocalTime()
                        wall.hour * 60 + wall.minute
                    }
                val bedtime = medianBedtimeMinutes(bedtimes)
                val locale = applicationContext.withAppLocale().resources.configuration.locales[0]
                val use24h = resolve24h(
                    preferencesRepository.timeFormatPreference.first(),
                    locale,
                    DateFormat.is24HourFormat(applicationContext)
                )
                // Tap-through: open the app straight on the wind-down toolkit.
                val openWindDownIntent = applicationContext.packageManager
                    .getLaunchIntentForPackage(applicationContext.packageName)?.apply {
                        putExtra(NotificationEngine.EXTRA_OPEN_WIND_DOWN, true)
                    }
                notificationEngine.showNotification(
                    // 2003: 2001 owns the alarm FGS, 2002 the weekly report, ids never share.
                    id = 2003,
                    channelId = NotificationEngine.CHANNEL_REMINDERS,
                    title = notificationEngine.text(R.string.notification_wind_down_title),
                    content = if (bedtime != null) {
                        notificationEngine.text(
                            R.string.notification_wind_down_with_time,
                            formatClock(bedtime / 60, bedtime % 60, locale, use24h)
                        )
                    } else {
                        notificationEngine.text(R.string.notification_wind_down)
                    },
                    intent = openWindDownIntent
                )
            }
            // Chain AFTER posting and use APPEND_OR_REPLACE so WorkManager never self-cancels
            // the currently running worker (F-31).
            scheduler.schedule(ExistingWorkPolicy.APPEND_OR_REPLACE)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

}
