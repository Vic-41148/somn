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
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.assessReadiness
import dev.vic41148.somn.core.domain.usecase.buildOutlook
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService

/**
 * Home screen widget that displays the last sleep session's score
 * and a contextual insight. Updates every 30 minutes via system
 * and on each onUpdate callback.
 */
class MorningBriefingWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SleepSessionDaoEntryPoint {
        fun sleepSessionDao(): SleepSessionDao
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetAsync.launch(this, appWidgetIds) { appWidgetId ->
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SleepTrackingService.ACTION_TRACKING_STATE_CHANGED) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, MorningBriefingWidget::class.java)
            )
            onUpdate(context, manager, ids)
        } else {
            super.onReceive(context, intent)
        }
    }

    private suspend fun updateWidget(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int
    ) {
        val localized = context.withAppLocale()
        run {
            val views = RemoteViews(context.packageName, R.layout.widget_morning_briefing)
            val launch = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pending = PendingIntent.getActivity(context, appWidgetId, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widget_morning_briefing_root, pending)

            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    SleepSessionDaoEntryPoint::class.java
                )
                val sleepSessionDao = entryPoint.sleepSessionDao()

                // SESS-04: morning briefing should reflect last night's main sleep, not a stray nap.
                // Readiness runs on lightweight domain copies (the entity→domain mapper lives
                // private in SleepRepository) with no debt/vitals here, the engine degrades
                // to sleep signals, which is all a 30-minute widget refresh needs.
                val recentEntities = sleepSessionDao.getRecentMainSleepSessions(14)
                val session = recentEntities.firstOrNull()

                if (session != null && session.isCompleted) {
                    val score = session.sleepScore

                    views.setTextViewText(R.id.widget_score, "$score")

                    val domainSessions = recentEntities.map {
                        SleepSession(
                            startTimeMillis = it.startTimeMillis,
                            sleepDurationMinutes = it.sleepDurationMinutes,
                            sleepScore = it.sleepScore,
                            isCompleted = it.isCompleted
                        )
                    }
                    val readiness = assessReadiness(domainSessions, null, null)
                    val hour = java.util.Calendar.getInstance()
                        .get(java.util.Calendar.HOUR_OF_DAY)
                    val insight = buildOutlook(readiness, null, null, isMorning = hour < 12, locale = localized.resources.configuration.locales[0])
                    views.setTextViewText(R.id.widget_insight, insight)
                } else {
                    views.setTextViewText(R.id.widget_score, "--")
                    views.setTextViewText(R.id.widget_insight, localized.getString(R.string.widget_briefing_empty))
                }

                appWidgetManager.updateAppWidget(appWidgetId, views)
            } catch (e: Exception) {
                // Fallback if DB not available
                views.setTextViewText(R.id.widget_score, "--")
                views.setTextViewText(R.id.widget_insight, localized.getString(R.string.widget_briefing_open))
                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }
    }
}
