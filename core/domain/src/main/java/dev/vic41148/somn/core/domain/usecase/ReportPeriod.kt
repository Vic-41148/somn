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
    locale: Locale = Locale.US,
    sessionIdsWithEpochs: Set<Long> = emptySet(),
    /** Explicit today so callers and the summary streak share one date; derived from [nowMillis] when null. */
    today: LocalDate? = null,
    /** This month's already-forgiven streak grace dates, threaded into the summary like History. */
    spentDates: Set<LocalDate> = emptySet()
): PeriodReport {
    // F-6: the window is [window.days] WAKE days ending today, inclusive:
    // Week = today-6..today (7 days), not an 8-day inclusive ms range. A night
    // that starts before midnight on firstDay-1 and wakes on firstDay belongs to
    // firstDay, so filtering on startTimeMillis would drop the oldest night of
    // every normal week.
    val zone = ZoneId.systemDefault()
    val resolvedToday = today ?: Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val firstDay = resolvedToday.minusDays(window.days - 1L)
    val cutoff = firstDay.atStartOfDay(zone).toInstant().toEpochMilli()
    val wakeWindow = firstDay..resolvedToday
    val inWindow = sessions.filter { it.isCompleted && it.wakeDay(zone) in wakeWindow }
    val summary = summarizeSessions(
        sessions = inWindow,
        excludeSinceMillis = excludeSinceMillis,
        today = resolvedToday,
        spentDates = spentDates,
        sessionIdsWithEpochs = sessionIdsWithEpochs,
        wakeWindow = wakeWindow
    )
    val nights = summary?.nights ?: 0
    val activeInWindow = mainSleepByWakeDay(inWindow, zone, excludeSinceMillis)
        .values.sortedBy { it.startTimeMillis }
    return PeriodReport(
        window = window,
        nightsTracked = nights,
        windowLabel = formatPeriodLabel(
            cutoff,
            resolvedToday.atStartOfDay(zone).toInstant().toEpochMilli(),
            locale
        ),
        calibration = if (locale.language == "ru") "$nights/${window.days} ночей"
        else "$nights/${window.days} nights",
        summary = summary,
        scoreTrend = activeInWindow.filter { it.countsTowardStageBaselines() }.map { it.sleepScore },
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
    // Cross-year ranges (e.g. the 365-day Year window) must show the start
    // year too, or "27 Dec – 27 Dec 2026" reads as a single day.
    val startLabel = if (start.year != end.year) start.format(dayMonthYear) else start.format(dayMonth)
    return "$startLabel – ${end.format(dayMonthYear)}"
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
    val stageEstimateCaption: String = "",
    /** Score-chart heading drawn by the renderer; localized by the model builders. */
    val chartHeading: String = "Nightly scores",
    /** Page footer drawn by the renderer; localized by the model builders. */
    val footer: String = "Generated on-device by Somn. Your data never left this phone."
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
            if (includeScores) {
                add(
                    t("Average score", "Средняя оценка") to
                        if (s.hasScoredSessions) "${s.avgScore}" else t("Not estimated", "—")
                )
            }
            add(t("Average sleep", "Средняя длительность сна") to formatDurationShort(s.avgDurationMinutes))
            add(
                t("Average efficiency", "Средняя эффективность") to
                    if (s.hasEstimatedEfficiency) "${s.avgEfficiencyPercent}%" else t("Not estimated", "—")
            )
            add(t("Total sleep", "Всего сна") to formatDurationShort(s.totalSleepMinutes))
            if (includeScores && s.hasScoredSessions) {
                add(t("Best night", "Лучшая ночь") to "${s.bestScore}")
                add(
                    t("Trend", "Тенденция") to when {
                        s.scoreDelta > 0 -> if (ru) "Растёт (+${s.scoreDelta})" else "Improving (+${s.scoreDelta})"
                        s.scoreDelta < 0 -> if (ru) "Снижается (${s.scoreDelta})" else "Declining (${s.scoreDelta})"
                        else -> t("Steady", "Стабильно")
                    }
                )
            }
            if (includeScores) {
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
        chartHeading = t("Nightly scores", "Оценки по ночам"),
        footer = t(
            "Generated on-device by Somn. Your data never left this phone.",
            "Сформировано на устройстве в Somn. Ваши данные не покидали этот телефон."
        ),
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

/**
 * 4.9 (F10, D7): clinician packet model - a 30-night summary table plus an
 * explicit Methods & Limitations section. The guardrail wording is the point:
 * phone-estimated stages are never presented as polysomnography, and breathing
 * pauses are reported as observed pauses >= 10s only, never as an AHI.
 */
fun toClinicianPdfModel(
    sessions: List<SleepSession>,
    includeScores: Boolean = true,
    locale: Locale = Locale.US,
    sessionIdsWithEpochs: Set<Long> = emptySet()
): ReportPdfModel {
    val ru = locale.language == "ru"
    fun t(en: String, ruText: String) = if (ru) ruText else en
    val zone = ZoneId.systemDefault()
    val last30 = sessions
        .filter { it.isCompleted }
        .sortedBy { it.startTimeMillis }
        .takeLast(30)
    val summary = summarizeSessions(last30, sessionIdsWithEpochs = sessionIdsWithEpochs)
    val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    val averageRows = if (summary == null) {
        listOf(t("Nights tracked", "Ночей с отслеживанием") to "0")
    } else {
        buildList {
            add(t("Nights in packet", "Ночей в пакете") to "${summary.nights}")
            add(
                t("Average sleep", "Средняя длительность сна") to
                    formatDurationShort(summary.avgDurationMinutes)
            )
            add(
                t("Average efficiency", "Средняя эффективность") to
                    if (summary.hasEstimatedEfficiency) "${summary.avgEfficiencyPercent}%" else t("Not estimated", "—")
            )
            if (includeScores) {
                add(
                    t("Average score", "Средняя оценка") to
                        if (summary.hasScoredSessions) {
                            "${summary.avgScore}"
                        } else {
                            t("Not estimated", "—")
                        }
                )
            }
        }
    }

    val nightlyRows = last30.map { session ->
        val date = Instant.ofEpochMilli(session.startTimeMillis).atZone(zone)
            .toLocalDate().format(dateFormat)
        // Diary nights carry no sensor efficiency or score: say so in the row
        // instead of presenting self-reported numbers as measured ones.
        val isDiary = session.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY
        val effText = if (isDiary || session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs)) {
            t("Not estimated", "—")
        } else {
            "${session.sleepEfficiency.toInt()}%"
        }
        val scoreText = if (isDiary) {
            "${t("diary score (self-reported)", "оценка дневника (самоотчёт)")} ${session.sleepScore}"
        } else {
            "${t("score", "оценка")} ${session.sleepScore}"
        }
        val value = if (includeScores) {
            "${formatDurationShort(session.sleepDurationMinutes)} · " +
                "$effText · $scoreText"
        } else {
            "${formatDurationShort(session.sleepDurationMinutes)} · $effText"
        }
        date to value
    }

    return ReportPdfModel(
        title = t("Somn Clinician Report", "Somn · Отчёт для врача"),
        subtitle = t("Last 30 nights", "Последние 30 ночей"),
        stageEstimateCaption = t(
            "Estimated from phone movement",
            "Оценка по движению телефона"
        ),
        chartHeading = t("Nightly scores", "Оценки по ночам"),
        footer = t(
            "Generated on-device by Somn. Your data never left this phone.",
            "Сформировано на устройстве в Somn. Ваши данные не покидали этот телефон."
        ),
        sections = listOf(
            ReportPdfSection(t("Summary", "Сводка"), averageRows),
            ReportPdfSection(t("30-night summary", "Сводка за 30 ночей"), nightlyRows),
            ReportPdfSection(
                t("Methods & Limitations", "Методы и ограничения"),
                listOf(
                    t("Sleep stages", "Стадии сна") to t(
                        "Estimated from phone movement (accelerometer and microphone " +
                            "heuristics). Phone estimates, not polysomnography (PSG): " +
                            "do not treat stage percentages as clinical measurements.",
                        "Оценены по движению телефона (эвристики акселерометра и микрофона). " +
                            "Оценки телефона, а не полисомнография: не считайте проценты стадий " +
                            "клиническими измерениями."
                    ),
                    t("Breathing pauses", "Паузы дыхания") to t(
                        "Observed breathing pauses >= 10s are reported as observed pauses " +
                            "only. This report does not diagnose sleep apnoea and never " +
                            "reports an AHI.",
                        "Наблюдаемые паузы дыхания >= 10s сообщаются только как " +
                            "наблюдаемые паузы. Этот отчёт не диагностирует апноэ сна " +
                            "и никогда не сообщает AHI."
                    ),
                    t("Diary nights", "Дневниковые ночи") to t(
                        "Diary entries are self-reported tapped blocks with no stage or " +
                            "audio data; they count toward duration only.",
                        "Дневниковые записи — это блоки, отмеченные пользователем, без " +
                            "данных о стадиях и звуке; они учитываются только по длительности."
                    ),
                    t("Scores", "Оценки") to t(
                        "Scores are wellness estimates from duration, regularity, and " +
                            "stage heuristics, not a medical assessment.",
                        "Оценки — это оценки самочувствия по длительности, регулярности " +
                            "и эвристикам стадий, а не медицинская оценка."
                    )
                )
            ),
            ReportPdfSection(
                t("About this report", "Об этом отчёте"),
                listOf(t("Note", "Примечание") to t(REPORT_PDF_DISCLAIMER, REPORT_PDF_DISCLAIMER_RU))
            )
        )
    )
}
