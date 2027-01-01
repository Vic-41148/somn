package dev.vic41148.somn.core.notifications

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.usecase.countsTowardStageBaselines
import dev.vic41148.somn.core.domain.usecase.hasUnestimatedEfficiency
import kotlinx.coroutines.flow.first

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
    private val preferencesRepository: SomnPreferencesRepository,
    private val notificationEngine: NotificationEngine
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val sevenDaysAgoMillis = System.currentTimeMillis() - (7 * 24 * 60 * 60 * 1000L)
            // SESS-04: naps/commute sessions would dilute the nightly score/duration/efficiency averages; SHIFT counts as a primary night.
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

            val showScores = runCatching {
                preferencesRepository.showStreaksScores.first()
            }.getOrDefault(true)
            val epochIds = sleepRepository.getSessionIdsWithEpochs()
            val scored = sessions.filter { it.countsTowardStageBaselines() }
            val avgScore = if (scored.isNotEmpty()) scored.map { it.sleepScore }.average() else 0.0
            val avgDuration = sessions.map { it.sleepDurationMinutes }.average()
            // Diary efficiency is self-reported: excluded from the sensor average
            // like its synthetic score (which `scored` above already drops).
            val efficiencyScored = sessions.filter {
                it.countsTowardStageBaselines() && !it.hasUnestimatedEfficiency(it.id in epochIds)
            }
            val avgEfficiency = if (efficiencyScored.isNotEmpty()) {
                efficiencyScored.map { it.sleepEfficiency }.average().toInt()
            } else null
            val totalNights = sessions.size

            val durationHours = (avgDuration / 60).toInt()
            val durationMins = (avgDuration % 60).toInt()

            // Diary-only weeks have no sensor score: use the no-score summary
            // instead of announcing a 0-point "recovering" week.
            val content = if (showScores && scored.isNotEmpty()) {
                val trend = when {
                    avgScore >= 80 -> notificationEngine.text(R.string.notification_weekly_trend_great)
                    avgScore >= 60 -> notificationEngine.text(R.string.notification_weekly_trend_steady)
                    avgScore >= 40 -> notificationEngine.text(R.string.notification_weekly_trend_fair)
                    else -> notificationEngine.text(R.string.notification_weekly_trend_recovering)
                }
                notificationEngine.text(
                    R.string.notification_weekly_summary,
                    totalNights,
                    avgScore.toInt(),
                    durationHours,
                    durationMins,
                    avgEfficiency ?: 0,
                    trend
                )
            } else {
                notificationEngine.text(
                    R.string.notification_weekly_summary_no_score,
                    totalNights,
                    durationHours,
                    durationMins,
                    avgEfficiency?.let { "$it%" } ?: "—"
                )
            }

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
