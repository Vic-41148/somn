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
 * 4x1 last-night strip: score plus one combined duration and efficiency line.
 * Tap opens the app. Re-renders on tracking-state changes (fresh numbers right
 * after Wake Up) plus the 30-minute system tick.
 */
class DailyStatsWidget : AppWidgetProvider() {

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
                ComponentName(context, DailyStatsWidget::class.java)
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
            val views = RemoteViews(context.packageName, R.layout.widget_daily_stats)
            views.setTextViewText(R.id.widget_daily_title, localized.getString(R.string.widget_daily_title))
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    SleepSessionDaoEntryPoint::class.java
                )
                val session = entryPoint.sleepSessionDao()
                    .getRecentMainSleepSessions(1).firstOrNull()
                // Gamification kill-switch (spec §6.6): hide the numeric score and ring,
                // raw duration/efficiency/stages stay. Best-effort read like RhythmWidget.
                val showScores = runCatching {
                    entryPoint.preferencesRepository().showStreaksScores.first()
                }.getOrDefault(true)

                if (session != null) {
                    views.setTextViewText(
                        R.id.widget_daily_score,
                        if (showScores) "${session.sleepScore}" else ""
                    )
                    views.setImageViewBitmap(
                        R.id.widget_daily_ring,
                        WidgetRings.drawScoreRing(
                            context,
                            if (showScores) session.sleepScore else 0,
                            WidgetRings.isNight(context)
                        )
                    )
                    views.setTextViewText(
                        R.id.widget_daily_duration,
                        "${formatDuration(localized, session.sleepDurationMinutes)} " +
                            "· ${session.sleepEfficiency.toInt()}%"
                    )
                    val wake = (100f - session.deepSleepPercent -
                        session.lightSleepPercent - session.remSleepPercent)
                        .coerceAtLeast(0f)
                    views.setImageViewBitmap(
                        R.id.widget_daily_stages,
                        WidgetCharts.drawStageBar(
                            context,
                            session.deepSleepPercent,
                            session.lightSleepPercent,
                            session.remSleepPercent,
                            wake
                        )
                    )
                    views.setTextViewText(
                        R.id.widget_daily_legend,
                        localized.getString(R.string.widget_daily_legend, session.deepSleepPercent.toInt(), session.remSleepPercent.toInt())
                    )
                } else {
                    views.setTextViewText(R.id.widget_daily_score, "--")
                    views.setImageViewBitmap(
                        R.id.widget_daily_ring,
                        WidgetRings.drawScoreRing(context, 0, WidgetRings.isNight(context))
                    )
                    views.setTextViewText(
                        R.id.widget_daily_duration,
                        localized.getString(R.string.widget_no_data)
                    )
                    views.setTextViewText(R.id.widget_daily_legend, "")
                    views.setImageViewBitmap(
                        R.id.widget_daily_stages,
                        WidgetCharts.drawStageBar(context, 0f, 0f, 0f, 0f)
                    )
                }
            } catch (e: Exception) {
                views.setTextViewText(R.id.widget_daily_score, "--")
                views.setImageViewBitmap(
                    R.id.widget_daily_ring,
                    WidgetRings.drawScoreRing(context, 0, WidgetRings.isNight(context))
                )
                views.setTextViewText(
                    R.id.widget_daily_duration,
                    localized.getString(R.string.widget_no_data)
                )
                views.setTextViewText(R.id.widget_daily_legend, "")
            }

            views.setOnClickPendingIntent(
                R.id.widget_daily_root,
                widgetMainLaunchPendingIntent(context, 10)
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    companion object {
        fun formatDuration(context: Context, totalMinutes: Int): String {
            val h = totalMinutes / 60
            val m = totalMinutes % 60
            return if (h > 0) context.getString(R.string.widget_hours_minutes, h, m)
            else context.getString(R.string.widget_minutes, m)
        }
    }
}
