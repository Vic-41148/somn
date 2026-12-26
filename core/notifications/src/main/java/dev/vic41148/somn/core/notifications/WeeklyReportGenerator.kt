package dev.vic41148.somn.core.notifications

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.domain.usecase.countsTowardStageBaselines

/**
 * WorkManager worker that generates a weekly sleep summary notification
 * every Sunday morning. Queries the last 7 days of sessions and computes
 * averages for score, duration, and efficiency.
 */
@HiltWorker
class WeeklyReportGenerator @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val sleepRepository: SleepRepository,
    private val notificationEngine: NotificationEngine
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val sevenDaysAgoMillis = System.currentTimeMillis() - (7 * 24 * 60 * 60 * 1000L)
            // SESS-04: naps/commute/shift sessions would dilute the nightly score/duration/efficiency averages.
            val sessions = sleepRepository.getMainSleepSessionsSince(sevenDaysAgoMillis)

            if (sessions.isEmpty()) {
                // No sessions this week, send encouragement
                notificationEngine.showNotification(
                    // 2002, NOT 2001: the alarm FGS owns id 2001 for its ongoing notification
                // (startForeground), so a weekly report sharing it would silently replace a
                // ringing alarm's notification (alerts must never share ids, per the 1001 fix).
                id = 2002,
                    channelId = NotificationEngine.CHANNEL_REPORTS,
                    title = notificationEngine.text(R.string.notification_weekly_title),
                    content = notificationEngine.text(R.string.notification_weekly_empty)
                )
                return Result.success()
            }

            val scored = sessions.filter { it.countsTowardStageBaselines() }
            val avgScore = if (scored.isNotEmpty()) scored.map { it.sleepScore }.average() else 0.0
            val avgDuration = sessions.map { it.sleepDurationMinutes }.average()
            val avgEfficiency = sessions.map { it.sleepEfficiency }.average()
            val totalNights = sessions.size

            val durationHours = (avgDuration / 60).toInt()
            val durationMins = (avgDuration % 60).toInt()

            val trend = when {
                avgScore >= 80 -> notificationEngine.text(R.string.notification_weekly_trend_great)
                avgScore >= 60 -> notificationEngine.text(R.string.notification_weekly_trend_steady)
                else -> notificationEngine.text(R.string.notification_weekly_trend_recovering)
            }

            val content = notificationEngine.text(
                R.string.notification_weekly_summary,
                totalNights,
                avgScore.toInt(),
                durationHours,
                durationMins,
                avgEfficiency.toInt(),
                trend
            )

            notificationEngine.showNotification(
                // 2002, NOT 2001: same rationale as the sibling call above (alarm FGS owns 2001).
                id = 2002,
                channelId = NotificationEngine.CHANNEL_REPORTS,
                title = notificationEngine.text(R.string.notification_weekly_title),
                content = content
            )

            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
