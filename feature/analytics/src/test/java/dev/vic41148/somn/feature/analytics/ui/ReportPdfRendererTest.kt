package dev.vic41148.somn.feature.analytics.ui

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.usecase.ReportSummary
import dev.vic41148.somn.core.domain.usecase.ReportWindow
import dev.vic41148.somn.core.domain.usecase.PeriodReport
import dev.vic41148.somn.core.domain.usecase.toReportPdfModel
import org.junit.Test
import java.util.Locale

class ReportPdfRendererTest {

    @Test
    fun `scoreTrendForExport strips score bars when showScores is false`() {
        val trend = listOf(75, 82, 91)
        assertThat(ReportPdfRenderer.scoreTrendForExport(showScores = false, trend)).isEmpty()
        assertThat(ReportPdfRenderer.scoreTrendForExport(showScores = true, trend)).isEqualTo(trend)
    }

    @Test
    fun `toReportPdfModel omits score rows when includeScores is false`() {
        val report = PeriodReport(
            window = ReportWindow.WEEK,
            nightsTracked = 2,
            windowLabel = "1 Sep – 7 Sep 2026",
            calibration = "2/7 nights",
            summary = ReportSummary(
                nights = 2,
                avgScore = 85,
                avgDurationMinutes = 450,
                avgEfficiencyPercent = 92,
                avgDeepPercent = 20,
                avgRemPercent = 22,
                bestScore = 90,
                scoreDelta = 10,
                streakNights = 2,
                graceUsed = 0,
                bankedNights = 0,
                totalSleepMinutes = 900
            ),
            scoreTrend = listOf(80, 90),
            sessionIds = listOf(10L, 11L)
        )
        val hiddenModel = toReportPdfModel(report, tagNames = emptyList(), includeScores = false, locale = Locale.US)
        val allLabels = hiddenModel.sections.flatMap { s -> s.rows.map { it.first } }
        assertThat(allLabels.none { it.contains("score", ignoreCase = true) }).isTrue()
    }
}
