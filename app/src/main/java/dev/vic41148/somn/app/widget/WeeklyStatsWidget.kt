package dev.vic41148.somn.app.widget

import dev.vic41148.somn.core.ui.localization.withAppLocale
import android.app.PendingIntent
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
import dev.vic41148.somn.app.MainActivity
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.data.database.dao.SleepSessionDao
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.SessionType
import kotlinx.coroutines.flow.first
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 2x2 last-7-days widget: average score, average sleep, nights tracked and
 * best night, main sleep only. Tap opens the app. Re-renders on
 * tracking-state changes (fresh numbers right after Wake Up) plus the
 * 30-minute system tick.
 */
class WeeklyStatsWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SleepSessionDaoEntryPoint {
        fun sleepSessionDao(): SleepSessionDao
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
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    SleepSessionDaoEntryPoint::class.java
                )
                val weekAgo = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
                val sessions = entryPoint.sleepSessionDao()
                    .getMainSleepSessionsSince(weekAgo)

                // Gamification kill-switch (spec §6.6): hide score, ring and Best;
                // average sleep and nights tracked are raw data and stay.
                val showScores = runCatching {
                    entryPoint.preferencesRepository().showStreaksScores.first()
                }.getOrDefault(true)

                val stats = computeWeeklyWidgetStats(sessions)
                if (stats != null) {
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
                    views.setViewVisibility(R.id.widget_weekly_ring_container, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_weekly_ring, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_weekly_score, View.VISIBLE)
                    views.setTextViewText(R.id.widget_weekly_score, "--")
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
            } catch (e: Exception) {
                views.setViewVisibility(R.id.widget_weekly_ring_container, View.VISIBLE)
                views.setViewVisibility(R.id.widget_weekly_ring, View.VISIBLE)
                views.setViewVisibility(R.id.widget_weekly_score, View.VISIBLE)
                views.setTextViewText(R.id.widget_weekly_score, "--")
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

internal fun computeWeeklyWidgetStats(sessions: List<SleepSessionEntity>): WeeklyWidgetStats? {
    if (sessions.isEmpty()) return null
    val avgMinutes = sessions.map { it.sleepDurationMinutes }.average().toInt()
    val scored = sessions.filter {
        it.sleepDurationMinutes > 0 && it.sessionType != SessionType.DIARY.name
    }
    return WeeklyWidgetStats(
        nights = sessions.size,
        avgMinutes = avgMinutes,
        avgScore = scored.takeIf { it.isNotEmpty() }?.map { it.sleepScore }?.average()?.toInt(),
        bestScore = scored.maxOfOrNull { it.sleepScore }
    )
}
