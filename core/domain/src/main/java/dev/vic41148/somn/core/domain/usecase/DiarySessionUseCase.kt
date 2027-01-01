package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession

/** Shortest diary block that can be saved as a night: 1-minute accidental taps never save. */
const val MIN_DIARY_SLEEP_MINUTES = 15

/** Longest diary block that can be saved as a night: a forgotten 48h+ block is not one night. */
const val MAX_DIARY_TIME_IN_BED_MINUTES = 24 * 60

/** Why a diary save was rejected, so the morning form can say what is actually wrong. */
enum class DiaryValidationError {
    /** Block (or the sleep left in it) is under [MIN_DIARY_SLEEP_MINUTES]. */
    TOO_SHORT,

    /** Block is over [MAX_DIARY_TIME_IN_BED_MINUTES]. */
    TOO_LONG,

    /** Stop is at or before start (backward clock jump or swapped times). */
    STOP_BEFORE_START,

    /** Latency + WASO consume the whole block. */
    LATENCY_WASO_EXCEEDS_BLOCK,

    /** Subjective quality outside 1..5. */
    INVALID_QUALITY,

    /** A save for this block is already in flight (double tap) or no block is open. */
    ALREADY_SAVING
}

/** Typed outcome of [DiarySessionUseCase.buildValidated]; the caller keeps the entry open on [Failure]. */
sealed interface DiaryBuildResult {
    data class Success(val session: SleepSession) : DiaryBuildResult
    data class Failure(val error: DiaryValidationError) : DiaryBuildResult
}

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
 * Blocks under [MIN_DIARY_SLEEP_MINUTES] of sleep or over
 * [MAX_DIARY_TIME_IN_BED_MINUTES] in bed are rejected with a typed
 * [DiaryValidationError] instead of saving as primary nights.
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
        timezoneId: String,
        oversleepThresholdMinutes: Int = 120,
        notes: String = ""
    ): SleepSession? = (buildValidated(
        startMillis = startMillis,
        stopMillis = stopMillis,
        latencyMinutes = latencyMinutes,
        awakenings = awakenings,
        wasoMinutes = wasoMinutes,
        subjectiveQuality = subjectiveQuality,
        targetMinutes = targetMinutes,
        timezoneId = timezoneId,
        oversleepThresholdMinutes = oversleepThresholdMinutes,
        notes = notes
    ) as? DiaryBuildResult.Success)?.session

    fun buildValidated(
        startMillis: Long,
        stopMillis: Long,
        latencyMinutes: Int,
        awakenings: Int,
        wasoMinutes: Int,
        subjectiveQuality: Int,
        targetMinutes: Int,
        timezoneId: String,
        oversleepThresholdMinutes: Int = 120,
        notes: String = ""
    ): DiaryBuildResult {
        if (subjectiveQuality !in 1..5) {
            return DiaryBuildResult.Failure(DiaryValidationError.INVALID_QUALITY)
        }
        if (stopMillis <= startMillis) {
            return DiaryBuildResult.Failure(DiaryValidationError.STOP_BEFORE_START)
        }
        val timeInBedMinutes = ((stopMillis - startMillis) / 60_000L).toInt()
        if (timeInBedMinutes < MIN_DIARY_SLEEP_MINUTES) {
            return DiaryBuildResult.Failure(DiaryValidationError.TOO_SHORT)
        }
        if (timeInBedMinutes > MAX_DIARY_TIME_IN_BED_MINUTES) {
            return DiaryBuildResult.Failure(DiaryValidationError.TOO_LONG)
        }
        val latency = latencyMinutes.coerceAtLeast(0)
        val waso = wasoMinutes.coerceAtLeast(0)
        val sleepMinutes = timeInBedMinutes - latency - waso
        if (sleepMinutes <= 0) {
            return DiaryBuildResult.Failure(DiaryValidationError.LATENCY_WASO_EXCEEDS_BLOCK)
        }
        if (sleepMinutes < MIN_DIARY_SLEEP_MINUTES) {
            return DiaryBuildResult.Failure(DiaryValidationError.TOO_SHORT)
        }

        val score = scoreForDuration(
            sleepMinutes = sleepMinutes,
            subjectiveQuality = subjectiveQuality,
            targetMinutes = targetMinutes
        )

        return DiaryBuildResult.Success(
            SleepSession(
                startTimeMillis = startMillis + latency * 60_000L,
                endTimeMillis = stopMillis,
                sleepDurationMinutes = sleepMinutes,
                timeInBedMinutes = timeInBedMinutes,
                sleepEfficiency = (sleepMinutes * 100f / timeInBedMinutes).coerceIn(0f, 100f),
                sleepOnsetMinutes = latency,
                wakeEvents = awakenings.coerceAtLeast(0),
                sleepScore = score,
                moodRating = subjectiveQuality,
                notes = notes,
                isCompleted = true,
                timezoneId = timezoneId,
                isHomeSleep = true,
                alarmUsed = false,
                isOversleep = sleepMinutes > targetMinutes + oversleepThresholdMinutes,
                sessionType = SessionType.DIARY
            )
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
