package dev.vic41148.somn.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.MenstrualCyclePhase
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.cappedDurationMinutes
import dev.vic41148.somn.core.domain.usecase.countsTowardStageBaselines
import dev.vic41148.somn.core.domain.usecase.formatDurationShort
import dev.vic41148.somn.core.domain.usecase.hasEstimatedStages
import dev.vic41148.somn.core.domain.usecase.hasUnestimatedEfficiency
import dev.vic41148.somn.core.domain.usecase.lifeStageBanner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/** DATA-03: which metric the trend line currently plots, one at a time, since the metrics do not share a scale. */
enum class TrendMetric(val displayName: String) {
    SCORE("Score"),
    DURATION_HOURS("Duration"),
    EFFICIENCY("Efficiency"),
    DEEP_PERCENT("Deep Sleep"),
    REM_PERCENT("REM Sleep")
}

/** One metric's headline numbers for the selected range, null when fewer than 2 sessions. */
data class TrendStats(
    val current: String,
    val average: String,
    val best: String,
    val delta: String,
    val deltaPositive: Boolean,
    val nights: Int
)
/** DATA-04: a run of consecutive days in the same menstrual cycle phase, in wall-clock millis. [startMillis, endMillis). */
data class CyclePhaseRun(val phase: MenstrualCyclePhase, val startMillis: Long, val endMillis: Long)

@HiltViewModel
class TrendsViewModel @Inject constructor(
    private val sleepRepository: SleepRepository,
    private val userProfileRepository: UserProfileRepository,
    preferencesRepository: dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
) : ViewModel() {

    /** Spec §6.6: off removes the Score metric everywhere on this screen. */
    val showStreaksScores: StateFlow<Boolean> = preferencesRepository.showStreaksScores
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    private val _selectedMetric = MutableStateFlow(TrendMetric.SCORE)
    val selectedMetric: StateFlow<TrendMetric> = _selectedMetric.asStateFlow()

    // SESS-04: trends are a bedtime-consistency signal, naps/commute/shift sessions would skew it,
    // the same reasoning CircadianViewModel already applies.
    /** DATA-03: one metric at a time, since the metrics do not share a scale. */
    val sessions: StateFlow<List<SleepSession>> = sleepRepository.observeMainSleepSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** All completed sessions including naps/commutes so [EveningAnchoredCard] can render short rest blocks. */
    val allCompletedSessions: StateFlow<List<SleepSession>> = sleepRepository.observeCompletedSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Session IDs that have at least one recorded epoch row (distinguishes flat tracked vs manual/diary). */
    val sessionIdsWithEpochs: StateFlow<Set<Long>> = sleepRepository.observeSessionIdsWithEpochs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /** Profile-derived deep-sleep target percent (age-adjusted). It is null until onboarding completes. */
    val deepSleepTargetPercent: StateFlow<Float?> = userProfileRepository.observeProfile()
        .map { it?.deepSleepTargetPercent }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** DATA-04: null when the user's profile does not have cycle tracking enabled/configured, screen hides the overlay entirely rather than showing an empty one. */    val cyclePhaseRuns: StateFlow<List<CyclePhaseRun>?> = combine(
        userProfileRepository.observeProfile(),
        sessions
    ) { profile, sessions ->
        // The code captures it into a local: lastPeriodStartDate lives in another module (core:domain), so
        // Kotlin will not smart-cast it to non-null from the guard below.
        val lastPeriodStart = profile?.lastPeriodStartDate
        if (profile == null || !profile.showCycleFeatures || lastPeriodStart == null) return@combine null
        if (sessions.isEmpty()) return@combine null

        val zone = ZoneId.systemDefault()
        val firstDay = Instant.ofEpochMilli(sessions.minOf { it.startTimeMillis }).atZone(zone).toLocalDate()
        val lastDay = Instant.ofEpochMilli(sessions.maxOf { it.startTimeMillis }).atZone(zone).toLocalDate()

        buildPhaseRuns(lastPeriodStart, profile.cycleLength, firstDay, lastDay, zone)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun selectMetric(metric: TrendMetric) {
        _selectedMetric.value = metric
    }

    /**
     * R5: pregnancy/postpartum context banner, the phase-run overlay above only fits
     * cycling users, so non-cycling life stages get their trend context as words.
     */
    val lifeStageBanner: StateFlow<String?> = userProfileRepository.observeProfile()
        .map { profile ->
            if (profile == null) null
            else lifeStageBanner(profile.lifeStage.name, profile.pregnancyTrimester)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Report range in days. A null value means all history. */
    private val _rangeDays = MutableStateFlow<Int?>(90)
    val rangeDays: StateFlow<Int?> = _rangeDays.asStateFlow()

    fun selectRange(days: Int?) {
        _rangeDays.value = days
    }

    /** Sessions inside the selected range, oldest first for charting. */
    val rangedSessions: StateFlow<List<SleepSession>> = combine(sessions, rangeDays) { list, days ->
        val filtered = if (days == null) list
        else {
            val cutoff = System.currentTimeMillis() - days * 24 * 60 * 60 * 1000L
            list.filter { it.startTimeMillis >= cutoff }
        }
        filtered.sortedBy { it.startTimeMillis }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** All completed sessions (including naps/commutes) inside the selected range for evening-anchored bars. */
    val rangedAllSessions: StateFlow<List<SleepSession>> = combine(allCompletedSessions, rangeDays) { list, days ->
        val filtered = if (days == null) list
        else {
            val cutoff = System.currentTimeMillis() - days * 24 * 60 * 60 * 1000L
            list.filter { it.startTimeMillis >= cutoff }
        }
        filtered.sortedBy { it.startTimeMillis }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Filters [sessions] down to nights with an honest value for [metric]. */
    fun sessionsForMetric(
        sessions: List<SleepSession>,
        metric: TrendMetric,
        sessionIdsWithEpochs: Set<Long>
    ): List<SleepSession> = when (metric) {
        TrendMetric.SCORE -> sessions.filter { it.countsTowardStageBaselines() }
        TrendMetric.DURATION_HOURS -> sessions
        // Diary efficiency is self-reported block arithmetic, not sensor-derived:
        // it stays out of the efficiency trend exactly like the synthetic score
        // stays out of the score trend (manual epochless nights still count).
        TrendMetric.EFFICIENCY -> sessions.filter {
            it.countsTowardStageBaselines() && !it.hasUnestimatedEfficiency(it.id in sessionIdsWithEpochs)
        }
        TrendMetric.DEEP_PERCENT,
        TrendMetric.REM_PERCENT -> sessions.filter { it.hasEstimatedStages() }
    }

    /** Sessions inside the selected range that carry an honest value for the active metric. */
    val metricSessions: StateFlow<List<SleepSession>> =
        combine(rangedSessions, _selectedMetric, showStreaksScores, sessionIdsWithEpochs) { list, selected, scores, epochIds ->
            val metric = if (!scores && selected == TrendMetric.SCORE) TrendMetric.DURATION_HOURS
            else selected
            sessionsForMetric(list, metric, epochIds)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Headline numbers for the selected metric + range. Change is latest vs the
     * period average (the card reads "Now against the average"), null only when
     * the range has no estimated nights for the metric: a single night compares against itself (F-13).
     * Coerces off Score when the kill-switch hides it. */
    val trendStats: StateFlow<TrendStats?> =
        combine(metricSessions, _selectedMetric, showStreaksScores) { list, selected, scores ->
            val metric = if (!scores && selected == TrendMetric.SCORE) TrendMetric.DURATION_HOURS
            else selected
            if (list.isEmpty()) return@combine null
            val values = list.map { valueFor(it, metric) }
            val current = values.last()
            val avg = values.average().toFloat()
            val best = values.max()
            val delta = current - avg
            TrendStats(
                current = formatTrendValue(current, metric),
                average = formatTrendValue(avg, metric),
                best = formatTrendValue(best, metric),
                delta = formatTrendValue(delta, metric, signed = true),
                deltaPositive = delta >= 0,
                nights = list.size
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal fun formatTrendValue(value: Float, metric: TrendMetric, signed: Boolean = false): String =
        when (metric) {
            TrendMetric.SCORE -> {
                val points = value.toInt()
                val sign = if (signed && points > 0) "+" else ""
                "$sign$points"
            }
            TrendMetric.DURATION_HOURS -> {
                val mins = (value * 60).toInt()
                val sign = if (signed && mins > 0) "+" else ""
                val abs = kotlin.math.abs(mins)
                val body = formatDurationShort(abs)
                if (mins < 0) "-$body" else "$sign$body"
            }
            TrendMetric.EFFICIENCY,
            TrendMetric.DEEP_PERCENT,
            TrendMetric.REM_PERCENT -> {
                val pct = value.toInt()
                val sign = if (signed && pct > 0) "+" else ""
                "$sign$pct%"
            }
        }

    fun valueFor(session: SleepSession, metric: TrendMetric): Float = when (metric) {
        TrendMetric.SCORE -> session.sleepScore.toFloat()
        TrendMetric.DURATION_HOURS -> session.cappedDurationMinutes() / 60f
        TrendMetric.EFFICIENCY -> session.sleepEfficiency
        TrendMetric.DEEP_PERCENT -> session.deepSleepPercent
        TrendMetric.REM_PERCENT -> session.remSleepPercent
    }

    /** Walks [firstDay, lastDay] day by day, compressing consecutive same-phase days into runs rather than one band per day. */
    private fun buildPhaseRuns(
        lastPeriodStart: LocalDate,
        cycleLength: Int,
        firstDay: LocalDate,
        lastDay: LocalDate,
        zone: ZoneId
    ): List<CyclePhaseRun> {
        val runs = mutableListOf<CyclePhaseRun>()
        var runStart: LocalDate? = null
        var runPhase: MenstrualCyclePhase? = null
        var cursor = firstDay

        fun flush(endExclusive: LocalDate) {
            val start = runStart ?: return
            val phase = runPhase ?: return
            runs.add(
                CyclePhaseRun(
                    phase = phase,
                    startMillis = start.atStartOfDay(zone).toInstant().toEpochMilli(),
                    endMillis = endExclusive.atStartOfDay(zone).toInstant().toEpochMilli()
                )
            )
        }

        while (!cursor.isAfter(lastDay)) {
            val phase = MenstrualCyclePhase.currentPhase(lastPeriodStart, cycleLength, cursor)
            if (phase != runPhase) {
                flush(cursor)
                runStart = cursor
                runPhase = phase
            }
            cursor = cursor.plusDays(1)
        }
        flush(lastDay.plusDays(1))

        return runs
    }
}
