package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession

/**
 * 4.8 (#40, D13): builds a completed DIARY session from tapped timestamps plus
 * the morning form. No sensors, no mic, no epochs - the user is the sensor.
 *
 * Duration math is honest about what was reported: asleep time is the tapped
 * block minus reported latency and WASO. The score is a labelled duration-only
 * sub-score (duration vs target, nudged by subjective quality); D13 keeps
 * diary nights out of stage/score baselines while their duration still counts
 * toward debt and readiness.
 *
 * Returns null for impossible entries (stop not after start, form consumes the
 * whole block, quality outside 1..5) - the caller keeps the entry open.
 */
class DiarySessionUseCase {

    fun build(
        startMillis: Long,
        stopMillis: Long,
        latencyMinutes: Int,
        awakenings: Int,
        wasoMinutes: Int,
        subjectiveQuality: Int,
        targetMinutes: Int,
        timezoneId: String
    ): SleepSession? {
        if (subjectiveQuality !in 1..5) return null
        if (stopMillis <= startMillis) return null
        val latency = latencyMinutes.coerceAtLeast(0)
        val waso = wasoMinutes.coerceAtLeast(0)
        val timeInBedMinutes = ((stopMillis - startMillis) / 60_000L).toInt()
        val sleepMinutes = timeInBedMinutes - latency - waso
        if (timeInBedMinutes <= 0 || sleepMinutes <= 0) return null

        val score = scoreForDuration(
            sleepMinutes = sleepMinutes,
            subjectiveQuality = subjectiveQuality,
            targetMinutes = targetMinutes
        )

        return SleepSession(
            startTimeMillis = startMillis + latency * 60_000L,
            endTimeMillis = stopMillis,
            sleepDurationMinutes = sleepMinutes,
            timeInBedMinutes = timeInBedMinutes,
            sleepEfficiency = (sleepMinutes * 100f / timeInBedMinutes).coerceIn(0f, 100f),
            sleepOnsetMinutes = latency,
            wakeEvents = awakenings.coerceAtLeast(0),
            sleepScore = score,
            moodRating = subjectiveQuality,
            notes = "",
            isCompleted = true,
            timezoneId = timezoneId,
            isHomeSleep = true,
            alarmUsed = false,
            sessionType = SessionType.DIARY
        )
    }

    /** Duration-and-quality sub-score shared by initial Diary build and retroactive time edits. */
    fun scoreForDuration(
        sleepMinutes: Int,
        subjectiveQuality: Int,
        targetMinutes: Int
    ): Int {
        val safeTarget = targetMinutes.coerceAtLeast(1)
        val durationRatio = (sleepMinutes.toFloat() / safeTarget).coerceAtMost(1.1f)
        val quality = subjectiveQuality.coerceIn(1, 5)
        return (durationRatio * 70f + quality * 6f).toInt().coerceIn(5, 95)
    }
}

/**
 * D13 primary-night rule: diary and shift-work blocks count as primary sleeps
 * (unlike naps and commute sessions) for streaks, debt, readiness, and Home.
 * Zero-duration rows (accidental start/stop taps saved by older builds) are
 * never nights: they carry no sleep and must not move any baseline.
 */
fun SleepSession.countsAsPrimaryNight(): Boolean =
    sleepDurationMinutes > 0 &&
        (sessionType == SessionType.MAIN_SLEEP ||
            sessionType == SessionType.DIARY ||
            sessionType == SessionType.SHIFT)

/**
 * D13 baseline rule: diary nights feed duration totals (debt, readiness,
 * streaks) but never stage percentages, scores, or sensor-derived baselines.
 * Zero-duration rows are excluded for the same reason as above.
 *
 */
fun SleepSession.countsTowardStageBaselines(): Boolean =
    sleepDurationMinutes > 0 && sessionType != SessionType.DIARY

/**
 * F-1: a low-movement night whose stages could not be estimated reports
 * 0/0/0 stage percentages. Its timing/duration/score still count (chronotype,
 * debt, readiness), but stage-percentage baselines (Deep/REM averages) must
 * exclude it instead of dragging them to zero.
 */
fun SleepSession.hasEstimatedStages(): Boolean =
    (deepSleepPercent + lightSleepPercent + remSleepPercent) > 0f
