package dev.vic41148.somn.app.widget

import dev.vic41148.somn.core.ui.localization.withAppLocale
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.cappedDurationMinutes
import dev.vic41148.somn.core.domain.usecase.countsTowardStageBaselines
import dev.vic41148.somn.core.domain.usecase.mainSleepByWakeDay
import dev.vic41148.somn.core.domain.usecase.wakeDay
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneId

/**
 * 2x2 last-7-days widget: average score, average sleep, nights tracked and
 * best night over the canonical 7 wake-day window ending today (longest
 * primary session per wake day, Rest Mode nights excluded), matching Home
 * "This Week". Tap opens the app. Re-renders on tracking-state changes
 * (fresh numbers right after Wake Up) plus the 30-minute system tick.
 */
class WeeklyStatsWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SleepRepositoryEntryPoint {
        fun sleepRepository(): SleepRepository
        fun preferencesRepository(): SomnPreferencesRepository
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetAsync.launch(this, appWidgetIds) { appWidgetId ->
            updateStats(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SleepTrackingService.ACTION_TRACKING_STATE_CHANGED) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, WeeklyStatsWidget::class.java)
            )
            onUpdate(context, manager, ids)
        } else {
            super.onReceive(context, intent)
        }
    }

    private suspend fun updateStats(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int
    ) {
        val localized = context.withAppLocale()
        run {
            val views = RemoteViews(context.packageName, R.layout.widget_weekly_stats)
            views.setTextViewText(R.id.widget_weekly_title, localized.getString(R.string.widget_weekly_title))
            // Kill-switch and Rest Mode are read before any branch so the empty
            // and error states honor them too (no leaked ring or "--" when off).
            var showScores = true
            var restModeSince: Long? = null
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    SleepRepositoryEntryPoint::class.java
                )
                showScores = runCatching {
                    entryPoint.preferencesRepository().showStreaksScores.first()
                }.getOrDefault(true)
                restModeSince = runCatching {
                    entryPoint.preferencesRepository().restModeSince.first()
                }.getOrNull()
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                // One extra day back: the query filters on start time, and a night that began
                // before the window's first midnight can still wake inside it (wake-day rule).
                val windowStart = today.minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
                val sessions = entryPoint.sleepRepository()
                    .getMainSleepSessionsSince(windowStart)
                val stats = computeWeeklyWidgetStats(
                    sessions = sessions,
                    zone = zone,
                    today = today,
                    excludeSinceMillis = restModeSince
                )
                applyWeeklyStatsWidgetState(context, localized, views, stats, showScores, failed = false)
            } catch (e: Exception) {
                applyWeeklyStatsWidgetState(context, localized, views, null, showScores, failed = true)
            }

            views.setOnClickPendingIntent(
                R.id.widget_weekly_root,
                widgetMainLaunchPendingIntent(context, 11)
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

internal data class WeeklyWidgetStats(
    val nights: Int,
    val avgMinutes: Int,
    val avgScore: Int?,
    val bestScore: Int?
)

/**
 * Weekly stats over the canonical wake-day window `today-6..today`: one
 * representative (longest) primary session per wake day, Rest Mode nights
 * excluded, capped durations, distinct wake-days counted. Diary nights count
 * toward duration/nights but never toward score/best.
 */
internal fun computeWeeklyWidgetStats(
    sessions: List<SleepSession>,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
    excludeSinceMillis: Long? = null
): WeeklyWidgetStats? {
    val window = today.minusDays(6)..today
    val deduped = mainSleepByWakeDay(sessions, zone, excludeSinceMillis)
        .values.filter { it.wakeDay(zone) in window }
    if (deduped.isEmpty()) return null
    val avgMinutes = deduped.map { it.cappedDurationMinutes() }.average().toInt()
    val scored = deduped.filter { it.countsTowardStageBaselines() }
    return WeeklyWidgetStats(
        nights = deduped.size,
        avgMinutes = avgMinutes,
        avgScore = scored.takeIf { it.isNotEmpty() }?.map { it.sleepScore }?.average()?.toInt(),
        bestScore = scored.maxOfOrNull { it.sleepScore }
    )
}

/**
 * Renders one widget state onto [views]. [failed] forces the empty/error
 * presentation; in every state the score ring, score text and Best stay hidden
 * when the gamification kill-switch is off.
 */
internal fun applyWeeklyStatsWidgetState(
    context: Context,
    localized: Context,
    views: RemoteViews,
    stats: WeeklyWidgetStats?,
    showScores: Boolean,
    failed: Boolean
) {
    if (stats != null && !failed) {
        val avgScore = stats.avgScore
        val ringVisibility = if (showScores) View.VISIBLE else View.GONE
        views.setViewVisibility(R.id.widget_weekly_ring_container, ringVisibility)
        views.setViewVisibility(R.id.widget_weekly_ring, ringVisibility)
        views.setViewVisibility(R.id.widget_weekly_score, ringVisibility)
        views.setTextViewText(
            R.id.widget_weekly_score,
            when {
                !showScores -> ""
                avgScore != null -> "$avgScore"
                else -> "—"
            }
        )
        views.setImageViewBitmap(
            R.id.widget_weekly_ring,
            WidgetRings.drawScoreRing(
                context,
                if (showScores && avgScore != null) avgScore else 0,
                WidgetRings.isNight(context)
            )
        )
        views.setTextViewText(
            R.id.widget_weekly_avg,
            localized.getString(R.string.widget_weekly_average, DailyStatsWidget.formatDuration(localized, stats.avgMinutes))
        )
        views.setTextViewText(
            R.id.widget_weekly_nights,
            localized.getString(R.string.widget_weekly_count, stats.nights)
        )
        views.setTextViewText(
            R.id.widget_weekly_best,
            if (showScores && stats.bestScore != null) {
                localized.getString(R.string.widget_weekly_best, stats.bestScore)
            } else {
                ""
            }
        )
    } else {
        val ringVisibility = if (showScores) View.VISIBLE else View.GONE
        views.setViewVisibility(R.id.widget_weekly_ring_container, ringVisibility)
        views.setViewVisibility(R.id.widget_weekly_ring, ringVisibility)
        views.setViewVisibility(R.id.widget_weekly_score, ringVisibility)
        views.setTextViewText(R.id.widget_weekly_score, if (showScores) "--" else "")
        views.setImageViewBitmap(
            R.id.widget_weekly_ring,
            WidgetRings.drawScoreRing(context, 0, WidgetRings.isNight(context))
        )
        views.setTextViewText(
            R.id.widget_weekly_avg,
            localized.getString(R.string.widget_no_data)
        )
        views.setTextViewText(R.id.widget_weekly_nights, "")
        views.setTextViewText(R.id.widget_weekly_best, "")
    }
}
