package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.ExternalVitalsSnapshot
import dev.vic41148.somn.core.domain.model.SleepDebt
import dev.vic41148.somn.core.domain.model.SleepSession
import java.util.Locale
import kotlin.math.sqrt

/**
 * Morning readiness verdict, "should I push today", computed from data already in the DB.
 * The WHOOP-Recovery / Oura-Readiness half of the loop Somn was missing: the sleep score
 * describes last night, readiness prescribes today.
 *
 * Rules, all deliberate:
 * - Personal baselines only (14-day windows over the user's own history), never
 *   population norms.
 * - Graceful degradation: phone-only users with no Health Connect vitals still get a
 *   number from sleep signals alone. Missing contributors are skipped (weights
 *   renormalize) and reported as `hasData = false`, never scored as zero.
 * - Debt dominance: a very short last night caps the verdict no matter how good the
 *   vitals look, because one bad night of physiology readings cannot offset lost sleep.
 * - Pure function, unit-tested independently of any ViewModel (same pattern as
 *   [summarizeSessions]).
 */
enum class ReadinessZone(val displayName: String) {
    READY("Ready"),
    STEADY("Steady"),
    REST("Rest")
    ;

    companion object {
        fun from(score: Int): ReadinessZone = when {
            score >= 67 -> READY
            score >= 34 -> STEADY
            else -> REST
        }
    }
}

data class ReadinessContributor(
    val label: String,
    /** One-line plain-language explanation, e.g. "1h 20m over 14 nights · Improving". */
    val detail: String,
    /** 0–100 sub-score. */
    val score: Int,
    val hasData: Boolean,
    /** Stable computation input, separate from localized display labels. */
    val weight: Float = 0f
)

data class ReadinessResult(
    val score: Int,
    val zone: ReadinessZone,
    val contributors: List<ReadinessContributor>,
    /** Completed nights inside the 14-day window, drives the n/14 calibration counter. */
    val nightsUsed: Int,
    val isCalibrated: Boolean
)

/**
 * Last-night wearable deltas vs the user's own 14-day median. All null when Health
 * Connect vitals are unavailable, the engine degrades to sleep signals (see above).
 * Positive HRV delta is good (higher variability = better recovery). For RHR and
 * temperature, closeness to baseline is good in either direction.
 */
data class VitalsDeviation(
    val restingHrDeltaBpm: Float? = null,
    val hrvDeltaMs: Float? = null,
    val tempDeltaCelsius: Float? = null
) {
    val hasAnyData: Boolean get() =
        restingHrDeltaBpm != null || hrvDeltaMs != null || tempDeltaCelsius != null
}

/**
 * Prior-day movement, for the activity contributor. Null fields when Health Connect has
 * nothing, the engine degrades to sleep signals instead of scoring missing data as zero.
 *
 * Scored against daily targets (10,000 steps / 45 active minutes) rather than a personal
 * baseline because step history is not persisted, an honest, documented exception to the
 * "personal baselines only" rule, and one that never fires without data.
 */
data class ActivityDeviation(
    val priorDaySteps: Int? = null,
    val priorDayActiveMinutes: Int? = null
) {
    val hasAnyData: Boolean get() = priorDaySteps != null || priorDayActiveMinutes != null
}

/**
 * Shared Home and Morning Briefing widget math: the last usable snapshot minus the
 * median of the window, per field. Snapshots must arrive oldest first by session
 * start. Snapshots without any data drop out; none usable gives an empty deviation,
 * which the engine skips instead of scoring zeros. One helper keeps the widget
 * verdict identical to Home for the same sessions and vitals.
 */
fun vitalsDeviation(snapshots: List<ExternalVitalsSnapshot>): VitalsDeviation {
    val snaps = snapshots.filter { it.hasAnyData }
    if (snaps.isEmpty()) return VitalsDeviation()
    val last = snaps.last()
    return VitalsDeviation(
        restingHrDeltaBpm = last.restingHeartRateBpm?.let {
            it - snaps.mapNotNull { s -> s.restingHeartRateBpm }.median()
        },
        hrvDeltaMs = last.avgHeartRateVariabilityMs?.let {
            it - snaps.mapNotNull { s -> s.avgHeartRateVariabilityMs }.median()
        },
        tempDeltaCelsius = last.avgSkinTemperatureCelsius?.let {
            it - snaps.mapNotNull { s -> s.avgSkinTemperatureCelsius }.median()
        }
    )
}

private fun List<Float>.median(): Float {
    if (isEmpty()) return 0f
    val sorted = sorted()
    return if (size % 2 == 1) sorted[size / 2]
    else (sorted[size / 2 - 1] + sorted[size / 2]) / 2f
}

private const val WINDOW_DAYS = 14
private const val CALIBRATED_NIGHTS = 3

/** Null when there is nothing to assess, callers render calibration/empty state. */
fun assessReadiness(
    sessions: List<SleepSession>,
    debt: SleepDebt?,
    vitals: VitalsDeviation? = null,
    /** R6: prior-day movement, contributes only when Health Connect has data. */
    activity: ActivityDeviation? = null,
    nowMillis: Long = System.currentTimeMillis(),
    /** Rest Mode boundary: sick nights leave the window entirely. */
    excludeSinceMillis: Long? = null,
    locale: Locale = Locale.ENGLISH
): ReadinessResult? {
    val russian = locale.language == "ru"
    val cutoff = nowMillis - WINDOW_DAYS * 24 * 60 * 60 * 1000L
    val window = sessions.filter {
        // Primary-night blocks only (excludes naps/commutes and zero-duration accidental taps).
        it.isCompleted && it.countsAsPrimaryNight() && it.startTimeMillis >= cutoff &&
            (excludeSinceMillis == null || it.startTimeMillis < excludeSinceMillis)
    }.sortedBy { it.startTimeMillis }
    if (window.isEmpty()) return null
    val last = window.last()

    val contributors = mutableListOf<ReadinessContributor>()

    // Last night (weight 0.30), sensor-backed sleep score only (Diary uses duration/debt/consistency).
    val lastHasSensorScore = last.countsTowardStageBaselines()
    contributors.add(
        ReadinessContributor(
            label = if (russian) "Прошлая ночь" else "Last night",
            detail = if (!lastHasSensorScore) {
                duration(last.sleepDurationMinutes, russian)
            } else if (russian) {
                "Оценка ${last.sleepScore} · ${duration(last.sleepDurationMinutes, russian)}"
            } else {
                "Score ${last.sleepScore} · ${formatDurationShort(last.sleepDurationMinutes)}"
            },
            score = if (lastHasSensorScore) last.sleepScore else 0,
            hasData = lastHasSensorScore,
            weight = 0.30f
        )
    )

    // Debt position (weight 0.25), 0 debt scores 100, 10h+ scores 0, linear between.
    if (debt != null) {
        val debtScore = ((1f - debt.totalDebtMinutes / 600f).coerceIn(0f, 1f) * 100).toInt()
        contributors.add(
            ReadinessContributor(
                label = if (russian) "Дефицит сна" else "Sleep debt",
                detail = if (russian) "${duration(debt.totalDebtMinutes, true)} за 14 ночей · ${trend(debt.trend.displayName, true)}"
                    else "${formatDurationShort(debt.totalDebtMinutes)} over 14 nights · ${debt.trend.displayName}",
                score = debtScore,
                hasData = true,
                weight = 0.25f
            )
        )
    }

    // Consistency (weight 0.20), bedtime variance across the window. Needs 3+ nights.
    val bedtimes = window.map { millisToMinutesOfDay(it.startTimeMillis) }
    if (bedtimes.size >= CALIBRATED_NIGHTS) {
        val stdev = circularStdevMinutes(bedtimes)
        val consistencyScore = ((1f - (stdev - 30f) / 150f).coerceIn(0f, 1f) * 100).toInt()
        contributors.add(
            ReadinessContributor(
                label = if (russian) "Регулярность" else "Consistency",
                detail = if (russian) "Время отхода ко сну меняется на ±${stdev.toInt()} мин"
                    else "Bedtimes vary ±${stdev.toInt()} min",
                score = consistencyScore,
                hasData = true,
                weight = 0.15f
            )
        )
    } else {
        contributors.add(
            ReadinessContributor(
                label = if (russian) "Регулярность" else "Consistency",
                detail = if (russian) "Нужно не менее $CALIBRATED_NIGHTS ночей" else "Needs $CALIBRATED_NIGHTS+ nights",
                score = 0,
                hasData = false,
                weight = 0.15f
            )
        )
    }

    // Vitals (weight 0.20), deviation from personal baseline, when available.
    if (vitals != null && vitals.hasAnyData) {
        val subs = mutableListOf<Float>()
        vitals.restingHrDeltaBpm?.let { d ->
            subs.add(((1f - (kotlin.math.abs(d) - 2f) / 6f).coerceIn(0f, 1f)) * 100)
        }
        vitals.hrvDeltaMs?.let { d ->
            // Higher-than-baseline HRV is good. Only shortfalls deduct.
            subs.add(((1f + d / 10f).coerceIn(0f, 1f)) * 100)
        }
        vitals.tempDeltaCelsius?.let { d ->
            subs.add(((1f - (kotlin.math.abs(d) - 0.2f) / 0.6f).coerceIn(0f, 1f)) * 100)
        }
        val vitalsScore = if (subs.isEmpty()) 0 else subs.average().toInt()
        contributors.add(
            ReadinessContributor(
                label = if (russian) "Ночные показатели" else "Overnight vitals",
                detail = vitalsDetail(vitals, russian),
                score = vitalsScore,
                hasData = subs.isNotEmpty(),
                weight = 0.20f
            )
        )
    }

    // Activity (weight 0.10), prior-day movement vs daily targets, when Health Connect
    // has steps or exercise sessions. Absent by default (no data → skipped, not zero).
    if (activity != null && activity.hasAnyData) {
        contributors.add(
            ReadinessContributor(
                label = if (russian) "Активность вчера" else "Yesterday's activity",
                detail = activityDetail(activity, russian),
                score = activityScore(activity),
                hasData = true,
                weight = 0.10f
            )
        )
    }

    val available = contributors.filter { it.hasData }
    val totalWeight = available.sumOf { it.weight.toDouble() }.toFloat()
    var score = if (totalWeight <= 0f) 0
    else (available.sumOf { it.score * it.weight.toDouble() } / totalWeight).toInt()

    // Debt dominance: a very short last night caps the verdict, good vitals cannot
    // offset lost sleep. Skip synthetic Diary scores (no sensor-backed score).
    if (lastHasSensorScore && last.sleepScore < 45) score = minOf(score, 59)

    return ReadinessResult(
        score = score.coerceIn(0, 100),
        zone = ReadinessZone.from(score.coerceIn(0, 100)),
        contributors = contributors,
        nightsUsed = window.size,
        isCalibrated = window.size >= CALIBRATED_NIGHTS
    )
}

private fun millisToMinutesOfDay(millis: Long): Int {
    val zone = java.time.ZoneId.systemDefault()
    val t = java.time.Instant.ofEpochMilli(millis).atZone(zone).toLocalTime()
    return t.hour * 60 + t.minute
}

/**
 * Standard deviation of bedtimes in minutes, midnight-aware: a 23:30 and a 00:30
 * bedtime are 60 minutes apart, not 23 hours. When the raw spread exceeds 12h the
 * early-morning times shift a day forward before measuring.
 */
fun circularStdevMinutes(minutesOfDay: List<Int>): Float {
    if (minutesOfDay.size < 2) return 0f
    val min = minutesOfDay.min()
    val max = minutesOfDay.max()
    val shifted = if (max - min > 720) minutesOfDay.map { if (it < 720) it + 1440 else it }
    else minutesOfDay
    val mean = shifted.average()
    return sqrt(shifted.sumOf { (it - mean) * (it - mean) } / shifted.size).toFloat()
}

private fun vitalsDetail(vitals: VitalsDeviation, russian: Boolean): String {
    val parts = mutableListOf<String>()
    vitals.restingHrDeltaBpm?.let {
        parts.add(if (russian) {
            "Пульс ${if (it >= 0) "+" else ""}${String.format(localeFor(true), "%.0f", it)} уд/мин от обычного"
        } else {
            "RHR ${if (it >= 0) "+" else ""}${"%.0f".format(it)} bpm vs usual"
        })
    }
    vitals.hrvDeltaMs?.let {
        parts.add(if (russian) {
            "ВСР ${if (it >= 0) "+" else ""}${String.format(localeFor(russian), "%.0f", it)} мс от обычного"
        } else {
            "HRV ${if (it >= 0) "+" else ""}${"%.0f".format(it)} ms vs usual"
        })
    }
    vitals.tempDeltaCelsius?.let {
        parts.add("${if (russian) "Температура" else "temp"} ${if (it >= 0) "+" else ""}${String.format(localeFor(russian), "%.1f", it)}°C ${if (russian) "от обычной" else "vs usual"}")
    }
    return parts.joinToString(" · ").ifEmpty { if (russian) "Нет данных о показателях здоровья" else "No vitals data" }
}

/** 0–100 from steps toward 10k and active minutes toward 45, averaged across whichever are present. */
private fun activityScore(activity: ActivityDeviation): Int {
    val subs = mutableListOf<Float>()
    activity.priorDaySteps?.let { subs.add((it / 10_000f).coerceIn(0f, 1f) * 100f) }
    activity.priorDayActiveMinutes?.let { subs.add((it / 45f).coerceIn(0f, 1f) * 100f) }
    return if (subs.isEmpty()) 0 else (subs.average()).toInt()
}

private fun activityDetail(activity: ActivityDeviation, russian: Boolean): String {
    val parts = mutableListOf<String>()
    activity.priorDaySteps?.let {
        parts.add(
            if (russian) {
                "${String.format(localeFor(true), "%,d", it)} ${stepsWord(it)}"
            } else {
                "%,d steps".format(it)
            }
        )
    }
    activity.priorDayActiveMinutes?.let { parts.add(if (russian) "$it мин активности" else "$it active min") }
    return parts.joinToString(" · ")
}

private fun duration(minutes: Int, russian: Boolean): String =
    if (!russian) formatDurationShort(minutes) else "${minutes / 60} ч ${minutes % 60} мин"

private fun stepsWord(n: Int): String = when {
    n % 10 == 1 && n % 100 != 11 -> "шаг"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "шага"
    else -> "шагов"
}

private fun trend(value: String, russian: Boolean): String = if (!russian) value else when (value) {
    "Improving" -> "Улучшается"
    "Worsening" -> "Ухудшается"
    else -> "Без изменений"
}

private fun localeFor(russian: Boolean): Locale = if (russian) Locale("ru") else Locale.ENGLISH
