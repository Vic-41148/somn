package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * R3 Reports: fixed reporting windows over the local session history.
 * YEAR doubles as the 12-month anniversary report, same engine, all-time data.
 */
enum class ReportWindow(val days: Int, val title: String) {
    WEEK(7, "Weekly Report"),
    MONTH(30, "Monthly Report"),
    YEAR(365, "Year in Review")
}

data class PeriodReport(
    val window: ReportWindow,
    /** Completed main-sleep nights inside the window, after the Rest Mode cut. */
    val nightsTracked: Int,
    /** "1 Sep – 5 Sep 2026" style label for headers and the PDF. */
    val windowLabel: String,
    /** "5/30 nights" calibration, every baseline-derived number shows its sample. */
    val calibration: String,
    /** Null when the window holds no usable nights, callers render the empty state. */
    val summary: ReportSummary?,
    /** Oldest→newest scores inside the window (cap applied by caller need), for PDF bars. */
    val scoreTrend: List<Int>,
    /** Session IDs belonging to this reporting window (respecting Rest Mode). */
    val sessionIds: List<Long> = emptyList()
)

/**
 * Pure builder: filters to completed sessions inside [window] ending at [nowMillis],
 * then reuses [summarizeSessions] so report math can never drift from History math.
 */
fun buildPeriodReport(
    sessions: List<SleepSession>,
    window: ReportWindow,
    excludeSinceMillis: Long? = null,
    nowMillis: Long = System.currentTimeMillis(),
    // Defaults stay English so the pure-domain tests and PDF copy are deterministic;
    // the UI passes the active app locale explicitly.
    locale: Locale = Locale.US
): PeriodReport {
    val cutoff = nowMillis - window.days * 24 * 60 * 60 * 1000L
    val inWindow = sessions.filter { it.isCompleted && it.startTimeMillis >= cutoff }
    val summary = summarizeSessions(inWindow, excludeSinceMillis)
    val nights = summary?.nights ?: 0
    val activeInWindow = inWindow
        .filter { excludeSinceMillis == null || it.startTimeMillis < excludeSinceMillis }
        .sortedBy { it.startTimeMillis }
    return PeriodReport(
        window = window,
        nightsTracked = nights,
        windowLabel = formatPeriodLabel(cutoff, nowMillis, locale),
        calibration = if (locale.language == "ru") "$nights/${window.days} ночей"
        else "$nights/${window.days} nights",
        summary = summary,
        scoreTrend = activeInWindow.map { it.sleepScore },
        sessionIds = activeInWindow.map { it.id }
    )
}

fun formatPeriodLabel(
    startMillis: Long,
    endMillis: Long,
    locale: Locale = Locale.US
): String {
    // Formatters take the app locale explicitly: the JVM default locale is not
    // guaranteed to follow the in-app language picker.
    val dayMonth = DateTimeFormatter.ofPattern("d MMM", locale)
    val dayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
    val zone = ZoneId.systemDefault()
    val start: LocalDate = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
    val end: LocalDate = Instant.ofEpochMilli(endMillis).atZone(zone).toLocalDate()
    return "${start.format(dayMonth)} – ${end.format(dayMonthYear)}"
}

/** Pure PDF content model, the framework renderer draws this, so the words stay unit-tested. */
data class ReportPdfSection(
    val heading: String,
    val rows: List<Pair<String, String>>
)

data class ReportPdfModel(
    val title: String,
    val subtitle: String,
    val sections: List<ReportPdfSection>,
    /** D2: honest label for movement-estimated stages, drawn under the subtitle. */
    val stageEstimateCaption: String = ""
)

/** Wellness framing only: the strongest claim the PDF ever makes is "mention to a doctor". */
const val REPORT_PDF_DISCLAIMER =
    "Wellness information only, not medical advice. " +
        "If anything here concerns you, it is worth mentioning to a doctor."

fun toReportPdfModel(
    report: PeriodReport,
    tagNames: List<String>,
    /** Spec §6.6: off drops every score-derived row, raw sleep numbers stay. */
    includeScores: Boolean = true,
    locale: Locale = Locale.US
): ReportPdfModel {
    val ru = locale.language == "ru"
    fun t(en: String, ruText: String) = if (ru) ruText else en
    val s = report.summary
    val statsRows = if (s == null) {
        listOf(t("Nights tracked", "Ночей с отслеживанием") to "0")
    } else {
        buildList {
            add(t("Nights tracked", "Ночей с отслеживанием") to "${s.nights}")
            if (includeScores) add(t("Average score", "Средняя оценка") to "${s.avgScore}")
            add(t("Average sleep", "Средняя длительность сна") to formatDurationShort(s.avgDurationMinutes))
            add(t("Average efficiency", "Средняя эффективность") to "${s.avgEfficiencyPercent}%")
            add(t("Total sleep", "Всего сна") to formatDurationShort(s.totalSleepMinutes))
            if (includeScores) {
                add(t("Best night", "Лучшая ночь") to "${s.bestScore}")
                add(
                    t("Trend", "Тенденция") to when {
                        s.scoreDelta > 0 -> if (ru) "Растёт (+${s.scoreDelta})" else "Improving (+${s.scoreDelta})"
                        s.scoreDelta < 0 -> if (ru) "Снижается (${s.scoreDelta})" else "Declining (${s.scoreDelta})"
                        else -> t("Steady", "Стабильно")
                    }
                )
                add(
                    t("Streak", "Серия") to if (ru) {
                        russianNights(s.streakNights)
                    } else {
                        "${s.streakNights} night" + if (s.streakNights == 1) "" else "s"
                    }
                )
            }
        }
    }
    val title = if (ru) {
        "Somn · " + when (report.window) {
            ReportWindow.WEEK -> "недельный отчёт"
            ReportWindow.MONTH -> "месячный отчёт"
            ReportWindow.YEAR -> "итоги года"
        }
    } else {
        "Somn ${report.window.title}"
    }
    return ReportPdfModel(
        title = title,
        subtitle = "${report.windowLabel} · ${report.calibration}",
        stageEstimateCaption = t("Estimated from phone movement", "Оценка по движению телефона"),
        sections = listOf(
            ReportPdfSection(t("Sleep summary", "Сводка сна"), statsRows),
            ReportPdfSection(
                t("Tags", "Метки"),
                if (tagNames.isEmpty()) {
                    listOf(t("Logged tags", "Записанные метки") to t("None this period", "Нет за этот период"))
                } else {
                    listOf(t("Logged tags", "Записанные метки") to tagNames.sorted().joinToString(", "))
                }
            ),
            ReportPdfSection(
                t("About this report", "Об этом отчёте"),
                listOf(t("Note", "Примечание") to t(REPORT_PDF_DISCLAIMER, REPORT_PDF_DISCLAIMER_RU))
            )
        )
    )
}

private fun russianNights(n: Int): String = when {
    n % 10 == 1 && n % 100 != 11 -> "$n ночь"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "$n ночи"
    else -> "$n ночей"
}

const val REPORT_PDF_DISCLAIMER_RU =
    "Информация о самочувствии, а не медицинская рекомендация. " +
        "Если что-то здесь вас беспокоит, об этом стоит рассказать врачу."
