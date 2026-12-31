package dev.vic41148.somn.feature.analytics.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.vic41148.somn.core.domain.usecase.ReportWindow
import dev.vic41148.somn.core.domain.usecase.buildPeriodReport
import dev.vic41148.somn.core.domain.usecase.formatDurationShort
import dev.vic41148.somn.core.domain.usecase.toClinicianPdfModel
import dev.vic41148.somn.core.domain.usecase.spentDatesForMonth
import dev.vic41148.somn.core.domain.usecase.toReportPdfModel
import dev.vic41148.somn.core.ui.components.MetricChip
import dev.vic41148.somn.core.ui.components.PillRow
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.SlidingPillSelector
import dev.vic41148.somn.feature.analytics.AnalyticsViewModel
import dev.vic41148.somn.feature.analytics.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * R3 Reports: in-app weekly/monthly/year-in-review screens plus on-device PDF
 * export. Anniversary = YEAR window. Same engine, all-time data, nothing paywalled.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreen(
    viewModel: AnalyticsViewModel = hiltViewModel(),
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessions by viewModel.sessions.collectAsState()
    val sessionIdsWithEpochs by viewModel.sessionIdsWithEpochs.collectAsState()
    val restModeSince by viewModel.restModeSince.collectAsState()
    val graceMonth by viewModel.graceMonth.collectAsState()
    val graceDatesCsv by viewModel.graceDatesCsv.collectAsState()
    /** Spec §6.6: off hides every score-derived chip and PDF row, raw sleep numbers stay. */
    val showScores by viewModel.showStreaksScores.collectAsState()
    var window by remember { mutableStateOf(ReportWindow.WEEK) }
    var status by remember { mutableStateOf<ReportStatus?>(null) }
    var generating by remember { mutableStateOf(false) }
    // Captured at composition: the export lambdas below are not composable and cannot
    // read LocalConfiguration themselves.
    val appLocale = LocalConfiguration.current.locales[0]
    val shareChooserTitle = stringResource(R.string.share_sleep_report)

    val report = remember(sessions, window, restModeSince, sessionIdsWithEpochs, graceMonth, graceDatesCsv) {
        val reportToday = java.time.LocalDate.now()
        buildPeriodReport(
            sessions,
            window,
            restModeSince,
            locale = appLocale,
            sessionIdsWithEpochs = sessionIdsWithEpochs,
            today = reportToday,
            spentDates = spentDatesForMonth(
                graceMonth,
                graceDatesCsv,
                java.time.YearMonth.from(reportToday)
            )
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.reports)) },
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
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SlidingPillSelector(
                options = listOf(
                    stringResource(R.string.week),
                    stringResource(R.string.month),
                    stringResource(R.string.report_year)
                ),
                selectedIndex = ReportWindow.entries.indexOf(window).coerceAtLeast(0),
                onSelect = { window = ReportWindow.entries[it] }
            )

            val summary = report.summary
            if (summary == null) {
                SleepCard {
                    Text(
                        stringResource(R.string.report_empty_period),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        stringResource(
                            when (window) {
                                ReportWindow.WEEK -> R.string.report_empty_explainer_week
                                ReportWindow.MONTH -> R.string.report_empty_explainer_month
                                ReportWindow.YEAR -> R.string.report_empty_explainer_year
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                SleepCard {
                    Text(report.windowLabel, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            R.string.report_nights_calibration,
                            nightsLabel(summary.nights),
                            report.calibration
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                PillRow {
                    if (showScores) {
                    MetricChip(
                        label = stringResource(R.string.average_score),
                        value = if (summary.hasScoredSessions) "${summary.avgScore}" else "—",
                        modifier = Modifier.weight(1f)
                    )
                    }
                    MetricChip(
                        label = stringResource(R.string.average_sleep),
                        value = formatDurationShort(summary.avgDurationMinutes),
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = stringResource(R.string.efficiency),
                        value = if (summary.hasEstimatedEfficiency) "${summary.avgEfficiencyPercent}%" else "—",
                        modifier = Modifier.weight(1f)
                    )
                }
                PillRow {
                    MetricChip(
                        label = stringResource(R.string.total_sleep),
                        value = formatDurationShort(summary.totalSleepMinutes),
                        modifier = Modifier.weight(1f)
                    )
                    if (showScores) {
                    MetricChip(
                        label = stringResource(R.string.best_night),
                        value = if (summary.hasScoredSessions) "${summary.bestScore}" else "—",
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = stringResource(R.string.trend),
                        value = if (!summary.hasScoredSessions) {
                            "—"
                        } else {
                            when {
                                summary.scoreDelta > 0 -> "+${summary.scoreDelta}"
                                else -> "${summary.scoreDelta}"
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    }
                }
                var pdfKind by remember { mutableStateOf("period") }
                val savePdfLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/pdf")
                ) { uri ->
                    if (uri == null) {
                        generating = false
                        return@rememberLauncherForActivityResult
                    }
                    scope.launch {
                        runCatching {
                            // 4.9: clinician packet = 30-night table + methods page,
                            // rendered by the same on-device PdfDocument path.
                            val model = if (pdfKind == "clinician") {
                                toClinicianPdfModel(
                                    sessions,
                                    includeScores = showScores,
                                    locale = appLocale,
                                    sessionIdsWithEpochs = sessionIdsWithEpochs
                                )
                            } else {
                                toReportPdfModel(
                                    report,
                                    viewModel.tagNamesFor(report.sessionIds),
                                    includeScores = showScores,
                                    locale = appLocale
                                )
                            }
                            val trend = if (pdfKind == "clinician") {
                                emptyList()
                            } else {
                                ReportPdfRenderer.scoreTrendForExport(showScores, report.scoreTrend)
                            }
                            withContext(Dispatchers.IO) {
                                context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                                    ReportPdfRenderer.renderToStream(model, trend, out)
                                } ?: error("Could not open destination")
                            }
                        }.onSuccess {
                            status = ReportStatus.Saved
                            generating = false
                        }.onFailure { e ->
                            status = ReportStatus.ExportFailed(e.message.orEmpty())
                            generating = false
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            generating = true
                            status = null
                            pdfKind = "period"
                            savePdfLauncher.launch("somn-${window.name.lowercase()}-report.pdf")
                        },
                        enabled = !generating,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            stringResource(
                                if (generating) R.string.report_saving else R.string.report_save_pdf
                            )
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                runCatching {
                                    val model = toReportPdfModel(
                                        report,
                                        viewModel.tagNamesFor(report.sessionIds),
                                        includeScores = showScores,
                                        locale = appLocale
                                    )
                                    val trend = ReportPdfRenderer.scoreTrendForExport(showScores, report.scoreTrend)
                                    val file = withContext(Dispatchers.IO) {
                                        ReportPdfRenderer.render(
                                            context,
                                            model,
                                            trend,
                                            "somn-${window.name.lowercase()}-report.pdf"
                                        )
                                    }
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    context.startActivity(
                                        Intent.createChooser(
                                            Intent(Intent.ACTION_SEND).apply {
                                                type = "application/pdf"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            },
                                            shareChooserTitle
                                        )
                                    )
                                }.onFailure { e ->
                                    status = ReportStatus.ShareFailed(e.message.orEmpty())
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.share_pdf)) }
                }
                OutlinedButton(
                    onClick = {
                        generating = true
                        status = null
                        pdfKind = "clinician"
                        savePdfLauncher.launch("somn-clinician-packet.pdf")
                    },
                    enabled = !generating,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.clinician_pdf_action)) }
            }
            status?.let { currentStatus ->
                val text = when (currentStatus) {
                    ReportStatus.Saved -> stringResource(R.string.report_pdf_saved)
                    is ReportStatus.ExportFailed -> stringResource(
                        R.string.report_export_failed,
                        currentStatus.message
                    )
                    is ReportStatus.ShareFailed -> stringResource(
                        R.string.report_share_failed,
                        currentStatus.message
                    )
                }
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private sealed interface ReportStatus {
    data object Saved : ReportStatus
    data class ExportFailed(val message: String) : ReportStatus
    data class ShareFailed(val message: String) : ReportStatus
}
