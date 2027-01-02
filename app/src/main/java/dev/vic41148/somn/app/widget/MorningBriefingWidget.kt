package dev.vic41148.somn.app.widget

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
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.ActivityDeviation
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import dev.vic41148.somn.core.domain.usecase.VitalsDeviation
import dev.vic41148.somn.core.domain.usecase.assessReadiness
import dev.vic41148.somn.core.domain.usecase.buildOutlook
import dev.vic41148.somn.core.domain.usecase.countsAsPrimaryNight
import dev.vic41148.somn.core.domain.usecase.isMorningBriefingHour
import dev.vic41148.somn.core.domain.usecase.vitalsDeviation
import dev.vic41148.somn.core.ui.localization.withAppLocale
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Home screen widget that displays the readiness verdict score and daily outlook,
 * matching Home's readiness, debt, Rest Mode, activity, vitals, and morning/evening
 * window rules. Updates every 30 minutes via system and on each onUpdate callback.
 */
class MorningBriefingWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MorningBriefingEntryPoint {
        fun sleepRepository(): SleepRepository
        fun userProfileRepository(): UserProfileRepository
        fun preferencesRepository(): SomnPreferencesRepository
        fun healthConnectRepository(): HealthConnectRepository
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
            val zone = ZoneId.systemDefault()
            val nowMillis = System.currentTimeMillis()
            val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
            val cutoff = today.minusDays(15).atStartOfDay(zone).toInstant().toEpochMilli()

            val sessions = sleepRepository.getMainSleepSessionsSince(cutoff)
            val prefs = entryPoint.preferencesRepository()
            val showScores = runCatching { prefs.showStreaksScores.first() }.getOrDefault(true)
            val restModeSince = runCatching { prefs.restModeSince.first() }.getOrNull()
            val profile = entryPoint.userProfileRepository().getProfile()
            val targetMinutes = ((profile?.targetSleepHours ?: 8f) * 60).toInt()

            val vitalsCutoff = nowMillis - 14L * 24 * 60 * 60 * 1000L
            val window = sessions.filter {
                it.isCompleted && it.countsAsPrimaryNight() && it.startTimeMillis >= vitalsCutoff &&
                    (restModeSince == null || it.startTimeMillis < restModeSince)
            }.sortedBy { it.startTimeMillis }
            val snaps = window.mapNotNull { windowSession ->
                runCatching { sleepRepository.getExternalVitals(windowSession.id) }.getOrNull()
            }.filter { it.hasAnyData }
            val vitals = if (window.isEmpty()) null else vitalsDeviation(snaps)
            val activity = runCatching {
                entryPoint.healthConnectRepository().readPriorDayActivity()
            }.getOrNull()
            val locale = localized.resources.configuration.locales[0]

            val state = buildMorningBriefingWidgetState(
                sessions = sessions,
                targetMinutes = targetMinutes,
                vitals = vitals,
                activity = activity,
                restModeSince = restModeSince,
                showScores = showScores,
                nowMillis = nowMillis,
                zone = zone,
                locale = locale,
                debtUseCase = debtUseCase
            )
            applyMorningBriefingWidgetState(localized, views, state)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        } catch (e: Exception) {
            // Fallback if DB not available
            views.setTextViewText(R.id.widget_score, "--")
            views.setTextViewText(R.id.widget_insight, localized.getString(R.string.widget_briefing_open))
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

internal sealed interface MorningBriefingWidgetState {
    data object Empty : MorningBriefingWidgetState
    data class Content(
        val readinessScore: Int?,
        val showScores: Boolean,
        val insight: String
    ) : MorningBriefingWidgetState
}

internal fun buildMorningBriefingWidgetState(
    sessions: List<SleepSession>,
    targetMinutes: Int,
    vitals: VitalsDeviation? = null,
    activity: ActivityDeviation? = null,
    restModeSince: Long? = null,
    showScores: Boolean = true,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.ENGLISH,
    debtUseCase: SleepDebtUseCase = SleepDebtUseCase()
): MorningBriefingWidgetState {
    val primarySessions = sessions.filter { it.isCompleted && it.countsAsPrimaryNight() }
    if (primarySessions.isEmpty()) return MorningBriefingWidgetState.Empty

    val zonedNow = Instant.ofEpochMilli(nowMillis).atZone(zone)
    val today: LocalDate = zonedNow.toLocalDate()
    val hour = zonedNow.hour
    val (debt, plan) = debtUseCase.calculate(
        sessions = primarySessions,
        targetSleepMinutes = targetMinutes,
        zone = zone,
        today = today,
        excludeSinceMillis = restModeSince
    )
    val readiness = assessReadiness(
        sessions = primarySessions,
        debt = debt,
        vitals = vitals,
        activity = activity,
        nowMillis = nowMillis,
        excludeSinceMillis = restModeSince,
        locale = locale,
        targetSleepMinutes = targetMinutes,
        showScores = showScores,
        zone = zone
    )
    val insight = buildOutlook(
        readiness = readiness,
        debt = debt,
        correlationInsight = null,
        recoveryMinutesHint = plan.additionalMinutesPerNight.takeIf { it > 0 },
        isMorning = isMorningBriefingHour(hour),
        restMode = restModeSince != null,
        activity = activity,
        zone = zone,
        locale = locale
    )
    return MorningBriefingWidgetState.Content(
        readinessScore = readiness?.score,
        showScores = showScores,
        insight = insight
    )
}

internal fun applyMorningBriefingWidgetState(
    localized: Context,
    views: RemoteViews,
    state: MorningBriefingWidgetState
) {
    when (state) {
        MorningBriefingWidgetState.Empty -> {
            views.setTextViewText(R.id.widget_score, "--")
            views.setTextViewText(
                R.id.widget_insight,
                localized.getString(R.string.widget_briefing_empty)
            )
        }
        is MorningBriefingWidgetState.Content -> {
            val scoreText = if (state.showScores && state.readinessScore != null) {
                "${state.readinessScore}"
            } else {
                "--"
            }
            views.setTextViewText(R.id.widget_score, scoreText)
            views.setTextViewText(R.id.widget_insight, state.insight)
        }
    }
}
