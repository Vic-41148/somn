package dev.vic41148.somn.feature.analytics.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.text.format.DateFormat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.core.ui.localization.formatClock
import dev.vic41148.somn.core.ui.localization.resolve24h
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.AssessmentConfidence
import dev.vic41148.somn.core.domain.model.ChronotypeAssessment
import dev.vic41148.somn.core.domain.model.JetLagRisk
import dev.vic41148.somn.core.domain.model.SeasonalAnalysis
import dev.vic41148.somn.core.domain.model.SocialJetLag
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.feature.analytics.CircadianViewModel
import dev.vic41148.somn.feature.analytics.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CircadianInsightsScreen(
    viewModel: CircadianViewModel = hiltViewModel(),
    onBack: () -> Unit
) {
    val chronotype by viewModel.chronotypeAssessment.collectAsState()
    val socialJetLag by viewModel.socialJetLag.collectAsState()
    val seasonalAnalysis by viewModel.seasonalAnalysis.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val timeFormatPref by viewModel.timeFormatPreference.collectAsState()
    val locale = LocalConfiguration.current.locales[0]
    val use24h = resolve24h(timeFormatPref, locale, DateFormat.is24HourFormat(LocalContext.current))
    val formatMidpoint: (java.time.LocalTime) -> String = { time ->
        formatClock(time.hour, time.minute, locale, use24h)
    }

    // Previous code caught and silently discarded any exception in chronotype/social-jetlag/seasonal
    // analysis (`// Ignore for now`). The screen then showed only stale/empty state forever.
    // Now it surfaces the error as a Snackbar, which matches the same pattern used elsewhere in the app.
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(errorMessage) {
        errorMessage?.let { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.circadian_insights)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (isLoading && chronotype == null && socialJetLag == null && seasonalAnalysis == null) {
                SleepCard(title = stringResource(R.string.rhythm_reading)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "The app reviews your recent nights.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            chronotype?.let { ChronotypeCard(it, formatMidpoint) }
            val lag = socialJetLag
            if (lag != null) SocialJetLagCard(lag, formatMidpoint) else SocialJetLagPendingCard()
            seasonalAnalysis?.let { SeasonalAnalysisCard(it) }
            if (!isLoading && chronotype == null && socialJetLag == null && seasonalAnalysis == null) {
                SleepCard(title = stringResource(R.string.not_enough_nights)) {
                    Text(
                        text = stringResource(R.string.circadian_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
fun ChronotypeCard(
    assessment: ChronotypeAssessment,
    formatMidpoint: (java.time.LocalTime) -> String = { it.toString() }
) {
    SleepCard(title = stringResource(R.string.chronotype)) {
            Text(
                stringResource(
                    R.string.chronotype_base,
                    stringResource(chronotypeLabelRes(assessment.questionnaireBased)).lowercaseFirst()
                ),
                style = MaterialTheme.typography.bodyLarge
            )

            Spacer(modifier = Modifier.height(8.dp))
            if (assessment.confidence != AssessmentConfidence.INSUFFICIENT) {
                Text(
                    stringResource(
                        R.string.chronotype_data_driven,
                        assessment.dataDriven?.let { stringResource(chronotypeLabelRes(it)).lowercaseFirst() }
                            ?: stringResource(R.string.unknown)
                    )
                )
                assessment.dataDrivenMidpoint?.let {
                    Text(stringResource(R.string.natural_midpoint, formatMidpoint(it)))
                }
                Text(
                    stringResource(
                        R.string.confidence_nights,
                        stringResource(confidenceLabelRes(assessment.confidence)).lowercaseFirst(),
                        nightsLabel(assessment.alarmFreeNightsUsed)
                    )
                )
                Text(
                    stringResource(
                        R.string.agreement,
                        stringResource(agreementLabelRes(assessment.agreementStatus)).lowercaseFirst()
                    )
                )
            } else {
                val progress = (assessment.alarmFreeNightsUsed.toFloat() /
                    ChronotypeAssessment.MIN_ALARM_FREE_NIGHTS).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    stringResource(
                        R.string.circadian_progress,
                        assessment.alarmFreeNightsUsed,
                        ChronotypeAssessment.MIN_ALARM_FREE_NIGHTS
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
    }
}

@Composable
fun SocialJetLagCard(
    lag: SocialJetLag,
    formatMidpoint: (java.time.LocalTime) -> String = { it.toString() }
) {
    SleepCard(title = stringResource(R.string.social_jet_lag)) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.weekday_midpoint))
                Text(formatMidpoint(lag.weekdayMidpoint))
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.weekend_midpoint))
                Text(formatMidpoint(lag.weekendMidpoint))
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(stringResource(R.string.difference_minutes, lag.jetLagMinutes), fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.risk_level, riskLabel(lag.riskLevel)))
            Spacer(modifier = Modifier.height(8.dp))
            Text(lag.insightFor(LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Shown instead of nothing when there is no weekday+weekend data yet to compute the lag. */
@Composable
private fun SocialJetLagPendingCard() {
    SleepCard(title = stringResource(R.string.social_jet_lag)) {
        Text(
            text = stringResource(R.string.social_jet_lag_pending),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// Risk levels are adjectives agreeing with "уровень" (masculine), unlike the confidence
// levels that agree with "достоверность" (feminine), so they cannot share one string map.
@Composable
private fun riskLabel(risk: JetLagRisk): String = stringResource(
    when (risk) {
        JetLagRisk.NONE -> R.string.risk_none
        JetLagRisk.MILD -> R.string.risk_mild
        JetLagRisk.MODERATE -> R.string.risk_moderate
        JetLagRisk.HIGH -> R.string.risk_high
    }
).replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }

@Composable
fun SeasonalAnalysisCard(analysis: SeasonalAnalysis) {
    SleepCard(title = stringResource(R.string.seasonal_trends)) {
            Text(
                stringResource(
                    R.string.current_season,
                    stringResource(seasonLabelRes(analysis.currentSeason)).lowercaseFirst()
                )
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (analysis.hasMultiSeasonData) {
                analysis.currentTrend?.let { trend ->
                    Text(
                        stringResource(
                            R.string.trend_value,
                            stringResource(seasonalTrendLabelRes(trend.type)).lowercaseFirst()
                        ),
                        fontWeight = FontWeight.Bold
                    )
                    Text(trend.insightFor(LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                 Text(
                     analysis.insightFor(LocalConfiguration.current.locales[0])
                         ?: stringResource(R.string.seasonal_empty_hint)
                 )
            }
    }
}
