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
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import kotlinx.coroutines.flow.first
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import dev.vic41148.somn.core.domain.usecase.assessReadiness
import dev.vic41148.somn.core.domain.usecase.buildOutlook
import dev.vic41148.somn.core.domain.usecase.vitalsDeviation
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService

/**
 * Home screen widget that displays the last sleep session's score
 * and a contextual insight. Updates every 30 minutes via system
 * and on each onUpdate callback.
 */
class MorningBriefingWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MorningBriefingEntryPoint {
        fun sleepRepository(): SleepRepository
        fun userProfileRepository(): UserProfileRepository
        fun preferencesRepository(): SomnPreferencesRepository
    }

    private val debtUseCase = SleepDebtUseCase()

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
            views.setOnClickPendingIntent(
                R.id.widget_morning_briefing_root,
                widgetMainLaunchPendingIntent(context, appWidgetId)
            )

            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    MorningBriefingEntryPoint::class.java
                )
                val sleepRepository = entryPoint.sleepRepository()

                // SESS-04: morning briefing should reflect last night's main sleep, not a stray nap.
                // Debt and vitals load the same way Home loads them (SleepDebtWidget debt
                // pattern, SleepTrackingViewModel.readinessVitals window), so the widget
                // verdict matches Home instead of degrading to sleep signals alone.
                val sessions = sleepRepository.getRecentMainSleepSessions(14)
                val session = sessions.firstOrNull()

                if (session != null && session.isCompleted) {
                    val score = session.sleepScore
                    // Gamification kill-switch (spec §6.6): hide the numeric score;
                    // the outlook insight (words, no ring) still renders.
                    val showScores = runCatching {
                        entryPoint.preferencesRepository().showStreaksScores.first()
                    }.getOrDefault(true)

                    views.setTextViewText(R.id.widget_score, if (showScores) "$score" else "--")

                    val profile = entryPoint.userProfileRepository().getProfile()
                    val targetMinutes = ((profile?.targetSleepHours ?: 8f) * 60).toInt()
                    val debt = debtUseCase.calculate(sessions, targetMinutes).first
                    val cutoff = System.currentTimeMillis() - 14 * 24 * 60 * 60 * 1000L
                    val window = sessions.filter { it.isCompleted && it.startTimeMillis >= cutoff }
                        .sortedBy { it.startTimeMillis }
                    val snaps = window.mapNotNull { windowSession ->
                        runCatching { sleepRepository.getExternalVitals(windowSession.id) }.getOrNull()
                    }
                    val vitals = if (window.isEmpty()) null else vitalsDeviation(snaps)
                    val locale = localized.resources.configuration.locales[0]
                    val readiness = assessReadiness(sessions, debt, vitals, locale = locale)
                    val hour = java.util.Calendar.getInstance()
                        .get(java.util.Calendar.HOUR_OF_DAY)
                    val insight = buildOutlook(readiness, debt, null, isMorning = hour < 12, locale = locale)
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
