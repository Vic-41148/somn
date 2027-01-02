package dev.vic41148.somn.app.widget

import dev.vic41148.somn.core.ui.localization.withAppLocale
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
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.usecase.cappedDurationMinutes
import dev.vic41148.somn.core.domain.usecase.mainSleepByWakeDay
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneId

/**
 * 4x2 weekly-rhythm widget (spec §4.4): 7 day bars plus an x/7 count, the
 * widget-level expression of the Consistency Streak. Bars show capped duration
 * against the profile target, color shows the stage mix via the score tier
 * (neutral for DIARY/unscored nights and when the kill-switch is off), Rest Mode
 * nights are excluded, unlogged nights are nubs. Tap opens the app. Re-renders
 * on tracking-state changes plus the system tick.
 */
class RhythmWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface RhythmEntryPoint {
        fun sleepRepository(): SleepRepository
        fun preferencesRepository(): SomnPreferencesRepository
        fun userProfileRepository(): UserProfileRepository
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetAsync.launch(this, appWidgetIds) { appWidgetId ->
            updateRhythm(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SleepTrackingService.ACTION_TRACKING_STATE_CHANGED) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, RhythmWidget::class.java)
            )
            onUpdate(context, manager, ids)
        } else {
            super.onReceive(context, intent)
        }
    }

    private suspend fun updateRhythm(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int
    ) {
        val localized = context.withAppLocale()
        run {
            val views = RemoteViews(context.packageName, R.layout.widget_rhythm)
            views.setTextViewText(R.id.widget_rhythm_title, localized.getString(R.string.widget_rhythm_title))
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    RhythmEntryPoint::class.java
                )
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                // One extra day back: the query filters on start time, and a night that began
                // before the window's first midnight can still wake inside it (wake-day rule).
                val windowStart = today.minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
                val sessions = entryPoint.sleepRepository()
                    .getMainSleepSessionsSince(windowStart)
                // Kill-switch, Rest Mode and target reads are best-effort: dead prefs
                // keep the previous defaults instead of blanking the widget.
                val showScores = runCatching {
                    entryPoint.preferencesRepository().showStreaksScores.first()
                }.getOrDefault(true)
                val restModeSince = runCatching {
                    entryPoint.preferencesRepository().restModeSince.first()
                }.getOrNull()
                val targetSleepMinutes = runCatching {
                    val profile = entryPoint.userProfileRepository().observeProfile().first()
                    ((profile?.targetSleepHours ?: 8.0f) * 60).toInt()
                }.getOrDefault(480)
                val state = buildRhythmWidgetState(
                    sessions = sessions,
                    zone = zone,
                    today = today,
                    showScores = showScores,
                    targetSleepMinutes = targetSleepMinutes,
                    excludeSinceMillis = restModeSince
                )
                views.setImageViewBitmap(
                    R.id.widget_rhythm_bars,
                    WidgetCharts.drawWeekBars(context, state.bars, WidgetRings.isNight(context), neutral = !showScores)
                )
                views.setTextViewText(
                    R.id.widget_rhythm_count,
                    rhythmWidgetCountText(localized, state.logged)
                )
            } catch (e: Exception) {
                views.setTextViewText(
                    R.id.widget_rhythm_count,
                    localized.getString(R.string.widget_no_data)
                )
            }

            views.setOnClickPendingIntent(
                R.id.widget_rhythm_root,
                widgetMainLaunchPendingIntent(context, 14)
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

internal data class RhythmWidgetState(
    val bars: List<WidgetCharts.WeekBar>,
    val logged: Int
)

/**
 * Bars for the 7 wake days ending [today]: longest primary session per wake
 * day, Rest Mode excluded, height from capped duration over the profile
 * target, neutral color for DIARY/non-overnight/unscored sessions.
 */
internal fun buildRhythmWidgetState(
    sessions: List<SleepSession>,
    zone: ZoneId,
    today: LocalDate,
    showScores: Boolean,
    targetSleepMinutes: Int,
    excludeSinceMillis: Long? = null
): RhythmWidgetState {
    val byDay = mainSleepByWakeDay(sessions, zone, excludeSinceMillis)
    val bars = (6 downTo 0).map { ago ->
        val session = byDay[today.minusDays(ago.toLong())]
        WidgetCharts.WeekBar(
            fraction = if (session == null) 0f
            else (session.cappedDurationMinutes() /
                targetSleepMinutes.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
            score = session?.sleepScore,
            hasSession = session != null,
            neutralColor = session != null && rhythmBarIsNeutral(session, showScores)
        )
    }
    return RhythmWidgetState(bars = bars, logged = bars.count { it.hasSession })
}

internal fun rhythmBarIsNeutral(session: SleepSession, showScores: Boolean): Boolean =
    !showScores ||
        session.sessionType == SessionType.DIARY ||
        !session.sessionType.isOvernightScored() ||
        session.sleepScore <= 0

internal fun rhythmWidgetCountText(localized: Context, logged: Int): String =
    localized.getString(
        if (logged == 1) R.string.widget_rhythm_count_one else R.string.widget_rhythm_count,
        logged
    )
