package dev.vic41148.somn.app.widget

import dev.vic41148.somn.core.ui.localization.withAppLocale
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.vic41148.somn.app.MainActivity
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.data.database.dao.SleepSessionDao
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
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

                if (sessions.isNotEmpty()) {
                    val avgScore = sessions.map { it.sleepScore }.average().toInt()
                    val avgMinutes = sessions.map { it.sleepDurationMinutes }.average().toInt()
                    val best = sessions.maxOf { it.sleepScore }
                    views.setTextViewText(
                        R.id.widget_weekly_score,
                        if (showScores) "$avgScore" else ""
                    )
                    views.setImageViewBitmap(
                        R.id.widget_weekly_ring,
                        WidgetRings.drawScoreRing(
                            context,
                            if (showScores) avgScore else 0,
                            WidgetRings.isNight(context)
                        )
                    )
                    views.setTextViewText(
                        R.id.widget_weekly_avg,
                        localized.getString(R.string.widget_weekly_average, DailyStatsWidget.formatDuration(localized, avgMinutes))
                    )
                    val nights = sessions.size
                    views.setTextViewText(
                        R.id.widget_weekly_nights,
                        localized.getString(R.string.widget_weekly_count, nights)
                    )
                    views.setTextViewText(
                        R.id.widget_weekly_best,
                        if (showScores) localized.getString(R.string.widget_weekly_best, best) else ""
                    )
                } else {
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
