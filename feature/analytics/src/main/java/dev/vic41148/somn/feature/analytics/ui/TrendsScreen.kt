package dev.vic41148.somn.feature.analytics.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import dev.vic41148.somn.core.ui.theme.CycleFollicular
import dev.vic41148.somn.core.ui.theme.CycleLuteal
import dev.vic41148.somn.core.ui.theme.CycleMenstrual
import dev.vic41148.somn.core.ui.theme.CycleOvulation
import dev.vic41148.somn.core.ui.theme.CyclePremenstrual
import dev.vic41148.somn.core.ui.theme.ScoreGood
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.MenstrualCyclePhase
import dev.vic41148.somn.core.ui.components.ColorLegend
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.SlidingPillSelector
import dev.vic41148.somn.core.ui.components.TrendBand
import dev.vic41148.somn.core.ui.components.TrendLineChart
import dev.vic41148.somn.core.ui.components.TrendPoint
import dev.vic41148.somn.feature.analytics.TrendMetric
import dev.vic41148.somn.feature.analytics.TrendStats
import dev.vic41148.somn.feature.analytics.TrendsViewModel
import dev.vic41148.somn.feature.analytics.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val trendDateFormat = SimpleDateFormat("d MMM", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrendsScreen(
    onBack: () -> Unit,
    viewModel: TrendsViewModel = hiltViewModel()
) {
    val sessions by viewModel.rangedSessions.collectAsState()
    val eveningSessions by viewModel.rangedAllSessions.collectAsState()
    val metricSessions by viewModel.metricSessions.collectAsState()
    val sessionIdsWithEpochs by viewModel.sessionIdsWithEpochs.collectAsState()
    val selectedMetric by viewModel.selectedMetric.collectAsState()
    val rangeDays by viewModel.rangeDays.collectAsState()
    val stats by viewModel.trendStats.collectAsState()
    val cyclePhaseRuns by viewModel.cyclePhaseRuns.collectAsState()
    val lifeStageNote by viewModel.lifeStageBanner.collectAsState()
    val deepSleepTargetPercent by viewModel.deepSleepTargetPercent.collectAsState()
    val deepTarget = deepSleepTargetPercent
    /** Spec §6.6: off drops the Score metric from the pill and every chart below. */
    val showScores by viewModel.showStreaksScores.collectAsState()
    val metricOptions = remember(showScores) {
        if (showScores) TrendMetric.entries
        else TrendMetric.entries.filter { it != TrendMetric.SCORE }
    }
    val metric = if (!showScores && selectedMetric == TrendMetric.SCORE) TrendMetric.DURATION_HOURS
    else selectedMetric

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.trends)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
        ) {
            // Render the range selector above the <2-night empty state so selecting a narrow
            // window (e.g. 7d) never traps the user without a way back to 90d / All (F-47).
            TrendRangeRow(
                selectedDays = rangeDays,
                onSelect = { viewModel.selectRange(it) }
            )

            Spacer(modifier = Modifier.height(16.dp))

            // F-13: a single night still summarizes (like History/Reports);
            // only a truly empty range shows the empty state.
            if (sessions.size < 1) {
                Text(
                    text = stringResource(R.string.trends_need_more_nights),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@Column
            }

            // R5: pregnancy/postpartum trend context, phase bands do not apply here.
            lifeStageNote?.let { note ->
                SleepCard {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Metric selector pill (DATA-03): the standardized sliding pill,
// same as the History range bar.
            SlidingPillSelector(
                options = metricOptions.map { stringResource(trendMetricLabelRes(it)) },
                selectedIndex = metricOptions.indexOf(metric).coerceAtLeast(0),
                onSelect = { viewModel.selectMetric(metricOptions[it]) }
            )

            Spacer(modifier = Modifier.height(16.dp))

            // 4.10: evening-anchored bars over the selected range - overnight
            // sleep reads as one block on the evening it started, with naps/commutes shown too.
            EveningAnchoredCard(sessions = eveningSessions)
            Spacer(modifier = Modifier.height(16.dp))

            stats?.let { TrendStatsCard(stats = it, metric = metric) }

            Spacer(modifier = Modifier.height(16.dp))

            // New chart instance per metric and range so the entrance animation replays on every switch.
            key(metric, rangeDays) {
            val scaleSuffix = if (metric == TrendMetric.SCORE) " (0-100)" else ""
            SleepCard(
                title = stringResource(
                    R.string.trend_chart_title,
                    stringResource(trendMetricLabelRes(metric)),
                    scaleSuffix,
                    nightsLabel(stats?.nights ?: metricSessions.size)
                )
            ) {
                if (metricSessions.isEmpty()) {
                    // Diary-only history has no sensor score/efficiency to chart:
                    // say that plainly instead of the flat-night stages copy.
                    val diaryOnlyEmpty = (metric == TrendMetric.SCORE || metric == TrendMetric.EFFICIENCY) &&
                        sessions.any {
                            it.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY
                        }
                    Text(
                        text = stringResource(
                            if (diaryOnlyEmpty) R.string.trends_diary_only_empty
                            else R.string.stages_not_estimated_note
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val avgValue = remember(metricSessions, metric) {
                        metricSessions.map { viewModel.valueFor(it, metric) }.average().toFloat()
                    }
                    val points = metricSessions.map {
                        TrendPoint(it.startTimeMillis, viewModel.valueFor(it, metric))
                    }
                    val bands = cyclePhaseRuns.orEmpty().map { run ->
                        TrendBand(
                            startMillis = run.startMillis,
                            endMillis = run.endMillis,
                            color = run.phase.toBandColor(),
                            label = stringResource(cyclePhaseLabelRes(run.phase))
                        )
                    } + if (metric == TrendMetric.DEEP_PERCENT && deepTarget != null) {
                        // Age-calibrated deep-sleep window, the same target±5% band that
                        // calculateDeepSleepScore marks as ideal, drawn behind the line.
                        listOf(
                            TrendBand(
                                startMillis = 0L,
                                endMillis = 0L,
                                color = ScoreGood.copy(alpha = 0.30f),
                                label = stringResource(R.string.trend_target),
                                valueRange = (deepTarget - 5f)..(deepTarget + 5f)
                            )
                        )
                    } else {
                        emptyList()
                    }

                    TrendLineChart(
                        series = listOf(points),
                        lineColors = listOf(MaterialTheme.colorScheme.primary),
                        bands = bands,
                        height = 220.dp,
                        yLabel = { value -> formatAxisValue(value, metric) },
                        averageLine = avgValue,
                        xLabels = listOf(
                            trendDateFormat.format(Date(metricSessions.first().startTimeMillis)),
                            trendDateFormat.format(Date(metricSessions.last().startTimeMillis))
                        ),
                        tableEntries = metricSessions.map {
                            trendDateFormat.format(Date(it.startTimeMillis)) to
                                formatAxisValue(viewModel.valueFor(it, metric), metric)
                        },
                        tableDeltaLabel = { delta -> formatDeltaValue(delta, metric) },
                        yMaxBound = if (metric == TrendMetric.DURATION_HOURS) null else 100f
                    )
                    if (metric == TrendMetric.DEEP_PERCENT && deepTarget != null) {
                        Text(
                            text = stringResource(R.string.deep_band_note, "%.0f".format(deepTarget)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Contributors: what moved under the score, so a dip reads as
            // duration vs efficiency vs deep sleep without switching pills.
            SleepCard(title = stringResource(R.string.contributors)) {
                val factors = listOf(
                    TrendMetric.SCORE,
                    TrendMetric.DURATION_HOURS,
                    TrendMetric.EFFICIENCY,
                    TrendMetric.DEEP_PERCENT
                ).filter { showScores || it != TrendMetric.SCORE }
                factors.chunked(2).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        row.forEach { factor ->
                            val factorSessions = viewModel.sessionsForMetric(sessions, factor, sessionIdsWithEpochs)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(trendMetricLabelRes(factor)),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                if (factorSessions.isEmpty()) {
                                    Text(
                                        text = "—",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    TrendLineChart(
                                        series = listOf(factorSessions.map {
                                            TrendPoint(
                                                it.startTimeMillis,
                                                viewModel.valueFor(it, factor)
                                            )
                                        }),
                                        lineColors = listOf(MaterialTheme.colorScheme.secondary),
                                        height = 110.dp,
                                        yLabel = { value -> formatAxisValue(value, factor) },
                                        yMaxBound = if (factor == TrendMetric.DURATION_HOURS) null else 100f
                                    )
                                }
                            }
                        }
                        if (row.size < 2) Spacer(modifier = Modifier.weight(1f))
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            if (!cyclePhaseRuns.isNullOrEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                CyclePhaseLegend()
            }
        }
    }
}

private fun formatAxisValue(value: Float, metric: TrendMetric): String = when (metric) {
    TrendMetric.SCORE -> "${value.toInt()}"
    TrendMetric.DURATION_HOURS -> "${value.toInt()}h"
    TrendMetric.EFFICIENCY -> "${value.toInt()}%"
    TrendMetric.DEEP_PERCENT -> "${value.toInt()}%"
    TrendMetric.REM_PERCENT -> "${value.toInt()}%"
}

/** Signed sister of [formatAxisValue] for table deltas and the Change stat. */
private fun formatDeltaValue(value: Float, metric: TrendMetric): String = when (metric) {
    TrendMetric.DURATION_HOURS -> formatTrendDurationSigned(value)
    else -> (if (value >= 0) "+" else "") + formatAxisValue(value, metric)
}

private fun formatTrendDurationSigned(value: Float): String {
    val mins = (value * 60).toInt()
    val sign = if (mins > 0) "+" else ""
    val abs = kotlin.math.abs(mins)
    val body = dev.vic41148.somn.core.domain.usecase.formatDurationShort(abs)
    return if (mins < 0) "-$body" else "$sign$body"
}

@Composable
private fun TrendRangeRow(
    selectedDays: Int?,
    onSelect: (Int?) -> Unit
) {
    val options = listOf(7 to "Week", 30 to "Month", 90 to "3 mo", null to "All")
    SlidingPillSelector(
        options = options.map { it.second },
        selectedIndex = options.indexOfFirst { it.first == selectedDays }.coerceAtLeast(0),
        onSelect = { onSelect(options[it].first) }
    )
}

/** Headline numbers above the chart, the screen used to show a bare line with no values. */
@Composable
private fun TrendStatsCard(stats: TrendStats, metric: TrendMetric) {
    SleepCard(title = stringResource(R.string.now_against_average)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            TrendMiniStat(value = stats.current, label = stringResource(R.string.trend_latest))
            TrendMiniStat(value = stats.average, label = stringResource(R.string.trend_average))
            TrendMiniStat(value = stats.best, label = stringResource(R.string.trend_best))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stats.delta,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (stats.deltaPositive) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
                )
                Text(
                    text = stringResource(R.string.trend_change),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TrendMiniStat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
/** DATA-04: low-alpha so the band reads as context behind the line, not a competing focal color. */
private fun MenstrualCyclePhase.toBandColor(): Color = when (this) {
    MenstrualCyclePhase.MENSTRUAL -> CycleMenstrual.copy(alpha = 0.18f)
    MenstrualCyclePhase.FOLLICULAR -> CycleFollicular.copy(alpha = 0.18f)
    MenstrualCyclePhase.OVULATION -> CycleOvulation.copy(alpha = 0.18f)
    MenstrualCyclePhase.LUTEAL -> CycleLuteal.copy(alpha = 0.18f)
    MenstrualCyclePhase.PREMENSTRUAL -> CyclePremenstrual.copy(alpha = 0.18f)
}

@Composable
private fun CyclePhaseLegend() {
    ColorLegend(
        title = stringResource(R.string.cycle_phase),
        entries = MenstrualCyclePhase.entries.map { phase ->
            phase.toBandColor().copy(alpha = 1f) to
                "${stringResource(cyclePhaseLabelRes(phase))} · ${stringResource(cyclePhaseImpactRes(phase))}"
        }
    )
}
