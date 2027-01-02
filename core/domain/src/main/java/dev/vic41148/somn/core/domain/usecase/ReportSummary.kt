package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Aggregate stats over a set of completed sessions, shared by History, Trends and Home.
 * Pure functions so the math stays unit-tested independently of any ViewModel.
 */
data class ReportSummary(
    val nights: Int,
    val avgScore: Int,
    val avgDurationMinutes: Int,
    val avgEfficiencyPercent: Int,
    val avgDeepPercent: Int,
    val avgRemPercent: Int,
    val bestScore: Int,
    /** Last (most recent) score minus first (oldest) score, positive means improving. */
    val scoreDelta: Int,
    /** Consecutive calendar days with at least one session, counting back from the newest. */
    val streakNights: Int,
    /** Grace nights the current streak run consumed, 0 when the run is unbroken. */
    val graceUsed: Int = 0,
    /** Halved previous-run credit kept after an unforgiven break, 0 when unbroken. */
    val bankedNights: Int = 0,
    val totalSleepMinutes: Int,
    /** False when no completed session in the summary has an estimated efficiency value. */
    val hasEstimatedEfficiency: Boolean = true,
    /**
     * False when every night in the summary is unscored for sensor baselines
     * (diary-only history): score rings/chips render an em dash instead of a
     * red 0. Duration and night counts stay valid either way.
     */
    val hasScoredSessions: Boolean = false
)

/**
 * F-2 retroactive cap for aggregate/list displays: sessions stored before the
 * timestamp-derived duration fix can carry epoch-count durations exceeding
 * time in bed (400m in a 394m bed). Aggregates cap at time in bed so no
 * summary ever presents sleep longer than the night itself. Sessions with no
 * recorded time in bed keep their stored duration.
 */
fun SleepSession.cappedDurationMinutes(): Int =
    if (timeInBedMinutes > 0) {
        sleepDurationMinutes.coerceIn(0, timeInBedMinutes)
    } else {
        sleepDurationMinutes.coerceAtLeast(0)
    }

/** Null when there is nothing to summarize, callers render their empty state instead. */
fun summarizeSessions(
    sessions: List<SleepSession>,
    /** Rest Mode boundary: nights on/after this are sick nights, not signal. */
    excludeSinceMillis: Long? = null,
    today: LocalDate = LocalDate.now(),
    /** This month's already-forgiven gap dates, read from DataStore by the caller. */
    spentDates: Set<LocalDate> = emptySet(),
    /** Session IDs that have at least one recorded epoch row (distinguishes flat tracked vs manual/diary). */
    sessionIdsWithEpochs: Set<Long> = emptySet(),
    /**
     * Canonical calendar window on wake day: only the longest primary session per
     * wake day inside this range counts, so a 7-day window can never report more
     * nights than days and future-dated rows cannot enter it.
     */
    wakeWindow: ClosedRange<LocalDate>? = null,
    zone: ZoneId = ZoneId.systemDefault()
): ReportSummary? {
    val primary = sessions.filter {
        it.isCompleted && it.countsAsPrimaryNight() &&
            (excludeSinceMillis == null || it.startTimeMillis < excludeSinceMillis)
    }
    if (primary.isEmpty()) return null
    fun dayOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    // One representative night per wake day (longest wins), the same rule the
    // Weekly Rhythm bars use, so split nights and duplicate primary blocks on
    // one day cannot double-count nights or skew duration/score averages.
    val completed = mainSleepByWakeDay(primary, zone).values.filter {
        wakeWindow == null || it.wakeDay(zone) in wakeWindow
    }
    if (completed.isEmpty()) return null
    val frozenDays = if (excludeSinceMillis == null) emptySet()
    else generateSequence(dayOf(excludeSinceMillis)) { it.plusDays(1) }
        .takeWhile { !it.isAfter(today) }.toSet()
    val consistency = computeConsistency(
        loggedDays = completed.map { it.wakeDay(zone) }.toSet(),
        today = today,
        spentDates = spentDates,
        frozenDays = frozenDays
    )
    // D13 (4.8): diary nights count as logged nights and duration, but their
    // duration-only sub-score and zero stage rows must not drag score/stage
    // averages - those stay over sensor-tracked nights only.
    val scored = completed.filter { it.countsTowardStageBaselines() }
    // F-1: stage percentages average only over nights with estimated stages;
    // score/duration averages keep every sensor night.
    val stageScored = scored.filter { it.hasEstimatedStages() }
    // v0.2.8: efficiency skips sessions that have epochs and no estimated stages;
    // manual/imported sessions (no epochs) keep their existing behavior. Diary
    // nights are excluded too: their efficiency is self-reported arithmetic over
    // the tapped block, not a sensor-derived value, so it must not feed the
    // sensor efficiency baseline (duration/night counts still include them).
    val efficiencyScored = completed.filter {
        it.countsTowardStageBaselines() && !it.hasUnestimatedEfficiency(it.id in sessionIdsWithEpochs)
    }
    val scoredByTime = scored.sortedBy { it.startTimeMillis }
    return ReportSummary(
        nights = completed.size,
        avgScore = scored.map { it.sleepScore }.average().toInt().let { if (scored.isEmpty()) 0 else it },
        avgDurationMinutes = completed.map { it.cappedDurationMinutes() }.average().toInt(),
        avgEfficiencyPercent = if (efficiencyScored.isEmpty()) 0 else efficiencyScored.map { it.sleepEfficiency }.average().toInt(),
        avgDeepPercent = if (stageScored.isEmpty()) 0 else stageScored.map { it.deepSleepPercent }.average().toInt(),
        avgRemPercent = if (stageScored.isEmpty()) 0 else stageScored.map { it.remSleepPercent }.average().toInt(),
        bestScore = scored.maxOfOrNull { it.sleepScore } ?: 0,
        scoreDelta = if (scoredByTime.isEmpty()) {
            0
        } else {
            scoredByTime.last().sleepScore - scoredByTime.first().sleepScore
        },
        streakNights = consistency.streak,
        graceUsed = consistency.graceUsed,
        bankedNights = consistency.bankedNights,
        totalSleepMinutes = completed.sumOf { it.cappedDurationMinutes() },
        hasEstimatedEfficiency = efficiencyScored.isNotEmpty(),
        hasScoredSessions = scored.isNotEmpty()
    )
}

/** "7h 12m", "45m", or "0m", never blank, so tiles always have something to show. */
fun formatDurationShort(totalMinutes: Int): String {
    if (totalMinutes <= 0) return "0m"
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}
