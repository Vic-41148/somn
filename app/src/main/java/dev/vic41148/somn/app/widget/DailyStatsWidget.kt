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
import dev.vic41148.somn.core.data.database.dao.SleepEpochDao
import dev.vic41148.somn.core.data.database.dao.SleepSessionDao
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.efficiencyNotEstimated
import dev.vic41148.somn.core.domain.usecase.timestampDerivedSleepDurationMinutes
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
        fun sleepEpochDao(): SleepEpochDao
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
                val epochEntities = if (session != null) {
                    runCatching { entryPoint.sleepEpochDao().getBySession(session.id) }.getOrDefault(emptyList())
                } else emptyList()
                val epochs = epochEntities.map { it.toDomainEpoch() }
                // Gamification kill-switch (spec §6.6): hide the numeric score and ring,
                // raw duration/efficiency/stages stay. Best-effort read like RhythmWidget.
                val showScores = runCatching {
                    entryPoint.preferencesRepository().showStreaksScores.first()
                }.getOrDefault(true)
                val mode = runCatching {
                    entryPoint.preferencesRepository().trackingMode.first()
                }.getOrDefault(TrackingMode.ACCELEROMETER)
                val placement = runCatching {
                    entryPoint.preferencesRepository().phonePlacement.first()
                }.getOrDefault(PhonePlacement.MATTRESS)

                val state = buildDailyWidgetState(session, epochs, showScores, mode, placement)
                applyDailyWidgetState(context, localized, views, state)
            } catch (e: Exception) {
                applyDailyWidgetState(context, localized, views, DailyWidgetState.Empty)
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

internal sealed interface DailyWidgetState {
    data object Empty : DailyWidgetState
    data class Content(
        val sleepScore: Int,
        val showScores: Boolean,
        val durationMinutes: Int,
        val efficiencyPercent: Int,
        val efficiencyEstimated: Boolean,
        val stagesEstimated: Boolean,
        val deepPercent: Float,
        val lightPercent: Float,
        val remPercent: Float
    ) : DailyWidgetState
}

internal fun buildDailyWidgetState(
    session: SleepSessionEntity?,
    hasEpochs: Boolean,
    showScores: Boolean
): DailyWidgetState {
    if (session == null) return DailyWidgetState.Empty
    val stagesEstimated = (session.deepSleepPercent + session.lightSleepPercent + session.remSleepPercent) > 0f
    val efficiencyEstimated = !(hasEpochs && !stagesEstimated)
    val cappedDuration = if (session.timeInBedMinutes > 0) {
        session.sleepDurationMinutes.coerceIn(0, session.timeInBedMinutes)
    } else {
        session.sleepDurationMinutes.coerceAtLeast(0)
    }
    return DailyWidgetState.Content(
        sleepScore = session.sleepScore,
        showScores = showScores,
        durationMinutes = cappedDuration,
        efficiencyPercent = session.sleepEfficiency.toInt(),
        efficiencyEstimated = efficiencyEstimated,
        stagesEstimated = stagesEstimated,
        deepPercent = session.deepSleepPercent,
        lightPercent = session.lightSleepPercent,
        remPercent = session.remSleepPercent
    )
}

internal fun buildDailyWidgetState(
    session: SleepSessionEntity?,
    epochs: List<SleepEpoch>,
    showScores: Boolean,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS
): DailyWidgetState {
    if (session == null) return DailyWidgetState.Empty
    val hasStageSums = (session.deepSleepPercent + session.lightSleepPercent + session.remSleepPercent) > 0f
    val stagesEstimated = hasStageSums && !AdaptiveStageClassifier.stagesNotEstimated(epochs, mode, placement)
    val efficiencyEstimated = !efficiencyNotEstimated(epochs, mode, placement) &&
        !(epochs.isNotEmpty() && !stagesEstimated)
    val durationMinutes = if (epochs.isNotEmpty()) {
        timestampDerivedSleepDurationMinutes(epochs, session.startTimeMillis, session.endTimeMillis)
    } else if (session.timeInBedMinutes > 0) {
        session.sleepDurationMinutes.coerceIn(0, session.timeInBedMinutes)
    } else {
        session.sleepDurationMinutes.coerceAtLeast(0)
    }
    return DailyWidgetState.Content(
        sleepScore = session.sleepScore,
        showScores = showScores,
        durationMinutes = durationMinutes,
        efficiencyPercent = session.sleepEfficiency.toInt(),
        efficiencyEstimated = efficiencyEstimated,
        stagesEstimated = stagesEstimated,
        deepPercent = session.deepSleepPercent,
        lightPercent = session.lightSleepPercent,
        remPercent = session.remSleepPercent
    )
}

private fun SleepEpochEntity.toDomainEpoch(): SleepEpoch = SleepEpoch(
    id = id,
    sessionId = sessionId,
    timestampMillis = timestampMillis,
    stage = runCatching { SleepStage.valueOf(stage) }.getOrDefault(SleepStage.UNKNOWN),
    movementMagnitude = movementMagnitude,
    movementVariability = movementVariability,
    vecRms = vecRms,
    deltaThetaMaxDeg = deltaThetaMaxDeg,
    audioMarginDb = audioMarginDb,
    featureVersion = featureVersion
)

internal fun applyDailyWidgetState(
    context: Context,
    localized: Context,
    views: RemoteViews,
    state: DailyWidgetState
) {
    when (state) {
        DailyWidgetState.Empty -> {
            views.setViewVisibility(R.id.widget_daily_ring_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_daily_ring, View.VISIBLE)
            views.setViewVisibility(R.id.widget_daily_score, View.VISIBLE)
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
            views.setViewVisibility(R.id.widget_daily_legend, View.GONE)
            views.setViewVisibility(R.id.widget_daily_stages, View.GONE)
            views.setImageViewBitmap(
                R.id.widget_daily_stages,
                WidgetCharts.drawStageBar(context, 0f, 0f, 0f, 0f)
            )
        }
        is DailyWidgetState.Content -> {
            val ringVisibility = if (state.showScores) View.VISIBLE else View.GONE
            views.setViewVisibility(R.id.widget_daily_ring_container, ringVisibility)
            views.setViewVisibility(R.id.widget_daily_ring, ringVisibility)
            views.setViewVisibility(R.id.widget_daily_score, ringVisibility)
            views.setTextViewText(
                R.id.widget_daily_score,
                if (state.showScores) "${state.sleepScore}" else ""
            )
            views.setImageViewBitmap(
                R.id.widget_daily_ring,
                WidgetRings.drawScoreRing(
                    context,
                    if (state.showScores) state.sleepScore else 0,
                    WidgetRings.isNight(context)
                )
            )
            val efficiencyText = if (state.efficiencyEstimated) "${state.efficiencyPercent}%" else "—"
            views.setTextViewText(
                R.id.widget_daily_duration,
                "${DailyStatsWidget.formatDuration(localized, state.durationMinutes)} · $efficiencyText"
            )
            if (state.stagesEstimated) {
                val wake = (100f - state.deepPercent - state.lightPercent - state.remPercent)
                    .coerceAtLeast(0f)
                views.setViewVisibility(R.id.widget_daily_stages, View.VISIBLE)
                views.setImageViewBitmap(
                    R.id.widget_daily_stages,
                    WidgetCharts.drawStageBar(
                        context,
                        state.deepPercent,
                        state.lightPercent,
                        state.remPercent,
                        wake
                    )
                )
                views.setViewVisibility(R.id.widget_daily_legend, View.VISIBLE)
                views.setTextViewText(
                    R.id.widget_daily_legend,
                    localized.getString(
                        R.string.widget_daily_legend,
                        state.deepPercent.toInt(),
                        state.remPercent.toInt()
                    )
                )
            } else {
                views.setViewVisibility(R.id.widget_daily_stages, View.GONE)
                views.setImageViewBitmap(
                    R.id.widget_daily_stages,
                    WidgetCharts.drawStageBar(context, 0f, 0f, 0f, 0f)
                )
                views.setTextViewText(R.id.widget_daily_legend, "")
                views.setViewVisibility(R.id.widget_daily_legend, View.GONE)
            }
        }
    }
}
