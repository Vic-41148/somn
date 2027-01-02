package dev.vic41148.somn.feature.habits.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.draw.clip
import dev.vic41148.somn.core.ui.components.ColorLegendItem
import dev.vic41148.somn.core.ui.theme.DebtMild
import dev.vic41148.somn.core.ui.theme.DebtModerate
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.DailyDebt
import dev.vic41148.somn.core.domain.model.DebtLevel
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.feature.habits.HabitViewModel
import dev.vic41148.somn.feature.habits.R
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepDebtDetailScreen(
    onBack: () -> Unit = {},
    viewModel: HabitViewModel = hiltViewModel()
) {
    val debt by viewModel.sleepDebt.collectAsState()
    val plan by viewModel.recoveryPlan.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()

    // The user reaches this screen by tapping the Sleep Debt card on Home. It had no TopAppBar/back
    // button at all and its route hides the bottom nav bar. It is a dead end with no visible way
    // back short of the system back gesture.
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sleep_debt)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.habit_sleep_debt_detail_back))
                    }
                }
            )
        }
    ) { padding ->
    Column(
        modifier = Modifier
            .padding(padding)
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.habit_sleep_debt_detail_last_nights),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(20.dp))

        if (isLoading || debt == null) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }

        val sleepDebt = debt!!
        val hasAnyData = sleepDebt.dailyBreakdown.any { it.hasData }

        // ---- Summary card ----
        DebtSummaryCard(
            debtMinutes = sleepDebt.totalDebtMinutes,
            level = sleepDebt.level,
            trend = sleepDebt.trend,
            hasAnyData = hasAnyData
        )

        Spacer(modifier = Modifier.height(20.dp))

        // ---- 14-day bar chart ----
        Text(
            text = stringResource(R.string.habit_sleep_debt_detail_breakdown),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(12.dp))
        DebtBarChart(days = sleepDebt.dailyBreakdown)

        Spacer(modifier = Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ColorLegendItem(color = MaterialTheme.colorScheme.primary, label = stringResource(R.string.habit_sleep_debt_detail_surplus))
            ColorLegendItem(color = MaterialTheme.colorScheme.error, label = stringResource(R.string.habit_sleep_debt_detail_deficit))
            ColorLegendItem(color = MaterialTheme.colorScheme.surfaceVariant, label = stringResource(R.string.habit_sleep_debt_detail_no_data))
        }

        // ---- Recovery plan ----
        plan?.let { recoveryPlan ->
            if (recoveryPlan.additionalMinutesPerNight > 0) {
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = stringResource(R.string.habit_sleep_debt_detail_plan),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(12.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                    ),
                    elevation = CardDefaults.cardElevation(0.dp)
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            RecoveryMetric(
                                label = stringResource(R.string.habit_sleep_debt_detail_extra),
                                value = stringResource(R.string.habit_sleep_debt_detail_extra_minutes, recoveryPlan.additionalMinutesPerNight)
                            )
                            RecoveryMetric(
                                label = stringResource(R.string.habit_sleep_debt_detail_bedtime),
                                value = stringResource(R.string.habit_sleep_debt_detail_earlier, recoveryPlan.suggestedBedtimeShiftMinutes)
                            )
                            RecoveryMetric(
                                label = stringResource(R.string.habit_sleep_debt_detail_recovery),
                                value = stringResource(R.string.habit_sleep_debt_detail_nights, recoveryPlan.estimatedRecoveryDays)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = recoveryPlan.explanationFor(LocalConfiguration.current.locales[0]),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
    }
}

// ---- Debt summary card ----

@Composable
private fun DebtSummaryCard(
    debtMinutes: Int,
    level: DebtLevel,
    trend: DebtTrend,
    hasAnyData: Boolean
) {
    val levelColor = when {
        !hasAnyData -> MaterialTheme.colorScheme.onSurfaceVariant
        level == DebtLevel.NONE -> MaterialTheme.colorScheme.primary
        level == DebtLevel.MILD -> DebtMild
        level == DebtLevel.MODERATE -> DebtModerate
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = levelColor.copy(alpha = 0.12f)
        ),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val debtH = debtMinutes / 60
            val debtM = debtMinutes % 60
            Text(
                text = when {
                    !hasAnyData -> "–"
                    debtMinutes == 0 -> stringResource(R.string.habit_sleep_debt_detail_no_debt)
                    debtH > 0 -> stringResource(R.string.habit_sleep_debt_detail_duration_hr, debtH, debtM)
                    else -> stringResource(R.string.habit_sleep_debt_detail_duration_min, debtM)
                },
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = levelColor
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = when {
                    !hasAnyData -> stringResource(R.string.habit_sleep_debt_detail_no_nights)
                    debtMinutes == 0 -> stringResource(R.string.habit_sleep_debt_detail_caught_up)
                    else -> stringResource(R.string.habit_sleep_debt_detail_accumulated)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasAnyData) {
                    // Level badge
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(levelColor.copy(alpha = 0.2f))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = stringResource(debtLevelLabelRes(level)),
                            style = MaterialTheme.typography.labelMedium,
                            color = levelColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                // Trend
                Text(
                    text = "${trend.glyph} ${stringResource(debtTrendLabelRes(trend))}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun debtLevelLabelRes(level: DebtLevel): Int = when (level) {
    DebtLevel.NONE -> R.string.debt_level_none
    DebtLevel.MILD -> R.string.debt_level_mild
    DebtLevel.MODERATE -> R.string.debt_level_moderate
    DebtLevel.SEVERE -> R.string.debt_level_severe
}

private fun debtTrendLabelRes(trend: DebtTrend): Int = when (trend) {
    DebtTrend.IMPROVING -> R.string.debt_trend_improving
    DebtTrend.STABLE -> R.string.debt_trend_stable
    DebtTrend.WORSENING -> R.string.debt_trend_worsening
    DebtTrend.INSUFFICIENT_DATA -> R.string.debt_trend_insufficient
}

// ---- 14-day bar chart ----

@Composable
private fun DebtBarChart(days: List<DailyDebt>) {
    // Day-of-month only: "d/M" wraps mid-date ("14/" + "12") in the ~19dp
    // per-bar column. Bars are sequential, month rollover stays readable.
    val dayFormatter = DateTimeFormatter.ofPattern("d")
    val maxHeight = 80.dp
    val surplusColor = MaterialTheme.colorScheme.primary
    val deficitColor = MaterialTheme.colorScheme.error
    val noDataColor = MaterialTheme.colorScheme.surfaceVariant

    // Animated bars
    var chartReady by remember { mutableStateOf(false) }
    LaunchedEffect(days) { chartReady = true }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            days.forEach { day ->
                val fraction = if (day.hasData) {
                    (kotlin.math.abs(day.debtMinutes).toFloat() / 240f).coerceIn(0.05f, 1f)
                } else 0.15f

                val animFraction by animateFloatAsState(
                    targetValue = if (chartReady) fraction else 0f,
                    animationSpec = tween(600),
                    label = "barAnim"
                )

                val barColor = when {
                    !day.hasData -> noDataColor
                    day.hasDeficit -> deficitColor
                    else -> surplusColor
                }

                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(maxHeight)
                            .graphicsLayer {
                                scaleY = animFraction
                                transformOrigin = TransformOrigin(0.5f, 1f)
                            }
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(barColor)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = day.date.format(dayFormatter),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

// ---- Recovery metric ----

@Composable
private fun RecoveryMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            textAlign = TextAlign.Center
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
            textAlign = TextAlign.Center
        )
    }
}
