package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReportPeriodTest {

    private val zone = ZoneId.systemDefault()

    private fun sessionDaysAgo(
        daysAgo: Long,
        score: Int = 70,
        completed: Boolean = true
    ): SleepSession {
        val date = LocalDate.now().minusDays(daysAgo)
        return SleepSession(
            startTimeMillis = date.atTime(23, 0).atZone(zone).toInstant().toEpochMilli(),
            endTimeMillis = date.plusDays(1).atTime(7, 0).atZone(zone).toInstant().toEpochMilli(),
            sleepDurationMinutes = 420,
            timeInBedMinutes = 450,
            sleepEfficiency = 90f,
            deepSleepPercent = 18f,
            remSleepPercent = 22f,
            sleepScore = score,
            isCompleted = completed
        )
    }

    @Test
    fun `empty window returns null summary`() {
        val report = buildPeriodReport(emptyList(), ReportWindow.WEEK)
        assertThat(report.summary).isNull()
        assertThat(report.nightsTracked).isEqualTo(0)
        assertThat(report.calibration).isEqualTo("0/7 nights")
    }

    @Test
    fun `week window excludes older nights`() {
        val sessions = listOf(sessionDaysAgo(2), sessionDaysAgo(30))
        val report = buildPeriodReport(sessions, ReportWindow.WEEK)
        assertThat(report.nightsTracked).isEqualTo(1)
        assertThat(report.calibration).isEqualTo("1/7 nights")
    }

    @Test
    fun `month window includes week-old nights`() {
        val sessions = listOf(sessionDaysAgo(2), sessionDaysAgo(20), sessionDaysAgo(60))
        val report = buildPeriodReport(sessions, ReportWindow.MONTH)
        assertThat(report.nightsTracked).isEqualTo(2)
        assertThat(report.calibration).isEqualTo("2/30 nights")
    }

    @Test
    fun `year window covers twelve months`() {
        val sessions = listOf(sessionDaysAgo(2), sessionDaysAgo(300), sessionDaysAgo(400))
        val report = buildPeriodReport(sessions, ReportWindow.YEAR)
        assertThat(report.nightsTracked).isEqualTo(2)
        assertThat(report.calibration).isEqualTo("2/365 nights")
    }

    @Test
    fun `week window is seven calendar days not eight`() {
        // F-6: today-6 is inside the week, today-7 is outside, and the label
        // spans exactly 7 calendar days.
        val inside = sessionDaysAgo(6).copy(id = 41L)
        val outside = sessionDaysAgo(7).copy(id = 42L)
        val report = buildPeriodReport(listOf(inside, outside), ReportWindow.WEEK)

        assertThat(report.nightsTracked).isEqualTo(1)
        assertThat(report.sessionIds).containsExactly(inside.id)

        val today = LocalDate.now(zone)
        val firstDay = today.minusDays(6)
        val dayMonth = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.US)
        val dayMonthYear = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.US)
        val startLabel = if (firstDay.year != today.year) {
            firstDay.format(dayMonthYear)
        } else {
            firstDay.format(dayMonth)
        }
        assertThat(report.windowLabel).isEqualTo(
            "$startLabel – ${today.format(dayMonthYear)}"
        )
    }

    @Test
    fun `month window is thirty calendar days not thirty-one`() {
        val inside = sessionDaysAgo(29).copy(id = 43L)
        val outside = sessionDaysAgo(30).copy(id = 44L)
        val report = buildPeriodReport(listOf(inside, outside), ReportWindow.MONTH)

        assertThat(report.sessionIds).containsExactly(inside.id)
    }

    @Test
    fun `incomplete sessions never count`() {
        val sessions = listOf(sessionDaysAgo(1, completed = false))
        val report = buildPeriodReport(sessions, ReportWindow.WEEK)
        assertThat(report.summary).isNull()
    }

    @Test
    fun `rest mode cut removes sick nights`() {
        val sick = sessionDaysAgo(1, score = 90)
        val healthy = sessionDaysAgo(3, score = 60)
        val report = buildPeriodReport(
            listOf(sick, healthy),
            ReportWindow.WEEK,
            excludeSinceMillis = sick.startTimeMillis
        )
        assertThat(report.nightsTracked).isEqualTo(1)
        assertThat(report.summary!!.avgScore).isEqualTo(60)
        assertThat(report.scoreTrend).containsExactly(60)
    }

    @Test
    fun `score trend is oldest to newest`() {
        val sessions = listOf(
            sessionDaysAgo(5, score = 50),
            sessionDaysAgo(1, score = 80)
        )
        val report = buildPeriodReport(sessions, ReportWindow.WEEK)
        assertThat(report.scoreTrend).containsExactly(50, 80).inOrder()
    }

    @Test
    fun `pdf model carries stats tags and disclaimer`() {
        val sessions = listOf(sessionDaysAgo(1, score = 80), sessionDaysAgo(2, score = 60))
        val report = buildPeriodReport(sessions, ReportWindow.WEEK)
        val model = toReportPdfModel(report, listOf("caffeine", "alcohol"))
        assertThat(model.title).contains("Weekly")
        assertThat(model.subtitle).contains("2/7 nights")
        val stats = model.sections.first { it.heading == "Sleep summary" }.rows.toMap()
        assertThat(stats["Average score"]).isEqualTo("70")
        assertThat(stats["Trend"]).isEqualTo("Improving (+20)")
        val tags = model.sections.first { it.heading == "Tags" }.rows.toMap()
        assertThat(tags["Logged tags"]).isEqualTo("alcohol, caffeine")
        val note = model.sections.first { it.heading == "About this report" }.rows.toMap()
        assertThat(note["Note"]).contains("mentioning to a doctor")
    }

    @Test
    fun `pdf model handles empty window honestly`() {
        val report = buildPeriodReport(emptyList(), ReportWindow.MONTH)
        val model = toReportPdfModel(report, emptyList())
        val stats = model.sections.first { it.heading == "Sleep summary" }.rows.toMap()
        assertThat(stats["Nights tracked"]).isEqualTo("0")
        val tags = model.sections.first { it.heading == "Tags" }.rows.toMap()
        assertThat(tags["Logged tags"]).isEqualTo("None this period")
    }

    @Test
    fun `pdf declining trend copy`() {
        val sessions = listOf(sessionDaysAgo(1, score = 50), sessionDaysAgo(2, score = 70))
        val report = buildPeriodReport(sessions, ReportWindow.WEEK)
        val model = toReportPdfModel(report, emptyList())
        val stats = model.sections.first { it.heading == "Sleep summary" }.rows.toMap()
        assertThat(stats["Trend"]).isEqualTo("Declining (-20)")
    }

    @Test
    fun `pdf model carries estimated from phone movement caption in both languages`() {
        val report = buildPeriodReport(emptyList(), ReportWindow.WEEK)

        val english = toReportPdfModel(report, emptyList(), locale = java.util.Locale.US)
        val russian = toReportPdfModel(report, emptyList(), locale = java.util.Locale("ru"))

        assertThat(english.stageEstimateCaption).isEqualTo("Estimated from phone movement")
        assertThat(russian.stageEstimateCaption).isEqualTo("Оценка по движению телефона")
    }

    @Test
    fun `pdf model carries chart heading and footer in both languages`() {
        val report = buildPeriodReport(emptyList(), ReportWindow.WEEK)

        val english = toReportPdfModel(report, emptyList(), locale = java.util.Locale.US)
        val russian = toReportPdfModel(report, emptyList(), locale = java.util.Locale("ru"))
        val russianClinician = toClinicianPdfModel(emptyList(), locale = java.util.Locale("ru"))

        assertThat(english.chartHeading).isEqualTo("Nightly scores")
        assertThat(english.footer).isEqualTo("Generated on-device by Somn. Your data never left this phone.")
        assertThat(russian.chartHeading).isEqualTo("Оценки по ночам")
        assertThat(russian.footer).isEqualTo("Сформировано на устройстве в Somn. Ваши данные не покидали этот телефон.")
        assertThat(russianClinician.chartHeading).isEqualTo("Оценки по ночам")
        assertThat(russianClinician.footer).isEqualTo(russian.footer)
    }

    @Test
    fun `period label includes start year only across calendar years`() {
        fun millis(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()

        // Same-year range keeps the compact form.
        assertThat(
            formatPeriodLabel(millis(LocalDate.of(2026, 11, 27)), millis(LocalDate.of(2026, 12, 27)), java.util.Locale.US)
        ).isEqualTo("27 Nov – 27 Dec 2026")
        // Cross-year range must not read as a single day.
        assertThat(
            formatPeriodLabel(millis(LocalDate.of(2025, 12, 27)), millis(LocalDate.of(2026, 12, 27)), java.util.Locale.US)
        ).isEqualTo("27 Dec 2025 – 27 Dec 2026")
    }

    @Test
    fun `pdf without scores keeps raw sleep numbers only`() {
        val sessions = listOf(sessionDaysAgo(1, score = 80), sessionDaysAgo(2, score = 60))
        val report = buildPeriodReport(sessions, ReportWindow.WEEK)
        val model = toReportPdfModel(report, emptyList(), includeScores = false)
        val stats = model.sections.first { it.heading == "Sleep summary" }.rows.toMap()
        assertThat(stats["Nights tracked"]).isEqualTo("2")
        assertThat(stats["Average sleep"]).isNotNull()
        assertThat(stats).doesNotContainKey("Average score")
        assertThat(stats).doesNotContainKey("Best night")
        assertThat(stats).doesNotContainKey("Trend")
        assertThat(stats).doesNotContainKey("Streak")
    }
}
