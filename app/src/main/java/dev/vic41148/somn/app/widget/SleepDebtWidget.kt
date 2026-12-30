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
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import dev.vic41148.somn.core.ui.localization.withAppLocale
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 4x2 sleep-debt widget (spec §4.3): running debt in hours, an AutoSleep-style
 * fill bar, and the single most-actionable recovery tip. Positive banked sleep
 * reads calm, never "winning". Tap opens the app. Re-renders on
 * tracking-state changes plus the 30-minute system tick, so the debt ages
 * without a new session.
 */
class SleepDebtWidget : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface DebtEntryPoint {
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
            updateDebt(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SleepTrackingService.ACTION_TRACKING_STATE_CHANGED) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, SleepDebtWidget::class.java)
            )
            onUpdate(context, manager, ids)
        } else {
            super.onReceive(context, intent)
        }
    }

    private suspend fun updateDebt(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int
    ) {
        val localized = context.withAppLocale()
        val views = RemoteViews(context.packageName, R.layout.widget_sleep_debt)
        views.setTextViewText(R.id.widget_debt_title, localized.getString(R.string.widget_debt_title))
        try {
            val entryPoint = EntryPointAccessors.fromApplication(
                context.applicationContext,
                DebtEntryPoint::class.java
            )
            val zone = ZoneId.systemDefault()
            val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
            val cutoff = today.minusDays(15).atStartOfDay(zone).toInstant().toEpochMilli()
            val sessions = entryPoint.sleepRepository().getMainSleepSessionsSince(cutoff)
            val profile = entryPoint.userProfileRepository().getProfile()
            val targetMinutes = ((profile?.targetSleepHours ?: 8f) * 60).toInt()
            val restModeSince = runCatching {
                entryPoint.preferencesRepository().restModeSince.first()
            }.getOrNull()

            val state = buildSleepDebtWidgetState(
                sessions = sessions,
                targetMinutes = targetMinutes,
                restModeSince = restModeSince,
                zone = zone,
                today = today,
                debtUseCase = debtUseCase
            )
            applySleepDebtWidgetState(localized, views, state)
        } catch (e: Exception) {
            applySleepDebtWidgetState(localized, views, SleepDebtWidgetState.Empty)
        }

        views.setOnClickPendingIntent(
            R.id.widget_debt_root,
            widgetMainLaunchPendingIntent(context, 12)
        )

        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    companion object {
        /** 10h scale: the bar fills as debt grows, empty means caught up. */
        const val BAR_MAX = 600

        internal fun formatDebt(context: Context, totalMinutes: Int): String =
            if (totalMinutes <= 0) context.getString(R.string.widget_none)
            else DailyStatsWidget.formatDuration(context, totalMinutes)

        internal fun tipFor(context: Context, totalDebtMinutes: Int, additionalPerNight: Int): String = when {
            totalDebtMinutes <= 0 -> context.getString(R.string.widget_debt_caught_up)
            additionalPerNight > 0 -> context.getString(
                R.string.widget_debt_extra, DailyStatsWidget.formatDuration(context, additionalPerNight)
            )
            else -> context.getString(R.string.widget_debt_early)
        }
    }
}

internal sealed interface SleepDebtWidgetState {
    data object Empty : SleepDebtWidgetState
    data class Content(
        val totalDebtMinutes: Int,
        val additionalMinutesPerNight: Int
    ) : SleepDebtWidgetState
}

internal fun buildSleepDebtWidgetState(
    sessions: List<SleepSession>,
    targetMinutes: Int,
    restModeSince: Long? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
    debtUseCase: SleepDebtUseCase = SleepDebtUseCase()
): SleepDebtWidgetState {
    val (debt, plan) = debtUseCase.calculate(
        sessions = sessions,
        targetSleepMinutes = targetMinutes,
        zone = zone,
        today = today,
        excludeSinceMillis = restModeSince
    )
    if (debt.dailyBreakdown.none { it.hasData }) {
        return SleepDebtWidgetState.Empty
    }
    return SleepDebtWidgetState.Content(
        totalDebtMinutes = debt.totalDebtMinutes,
        additionalMinutesPerNight = plan.additionalMinutesPerNight
    )
}

internal fun applySleepDebtWidgetState(
    localized: Context,
    views: RemoteViews,
    state: SleepDebtWidgetState
) {
    when (state) {
        SleepDebtWidgetState.Empty -> {
            views.setTextViewText(R.id.widget_debt_value, "--")
            views.setProgressBar(R.id.widget_debt_bar, SleepDebtWidget.BAR_MAX, 0, false)
            views.setTextViewText(
                R.id.widget_debt_tip,
                localized.getString(R.string.widget_no_data)
            )
        }
        is SleepDebtWidgetState.Content -> {
            views.setTextViewText(
                R.id.widget_debt_value,
                SleepDebtWidget.formatDebt(localized, state.totalDebtMinutes) + " · " +
                    localized.getString(
                        if (state.totalDebtMinutes <= 0) R.string.widget_ahead else R.string.widget_behind
                    )
            )
            views.setProgressBar(
                R.id.widget_debt_bar,
                SleepDebtWidget.BAR_MAX,
                state.totalDebtMinutes.coerceIn(0, SleepDebtWidget.BAR_MAX),
                false
            )
            views.setTextViewText(
                R.id.widget_debt_tip,
                SleepDebtWidget.tipFor(localized, state.totalDebtMinutes, state.additionalMinutesPerNight)
            )
        }
    }
}
