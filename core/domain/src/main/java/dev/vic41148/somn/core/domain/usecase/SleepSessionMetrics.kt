package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage

/** Mirrors the ~30s epoch-write cadence in sleep tracking collectors (REL-02 heartbeat). */
const val EPOCH_DURATION_MS = 30_000L

/**
 * F-2 duration shared by finalization and display: sleep minutes summed from
 * real epoch timestamp spans (each non-awake epoch contributes until the next
 * epoch or session end, capped at one epoch length), capped at the session
 * span rounded up to whole minutes. Burst/duplicate timestamps contribute ~0,
 * so the result can never exceed time in bed. Display callers use this to show
 * honest durations for sessions stored before the fix (e.g. restored backups).
 */
fun timestampDerivedSleepDurationMinutes(
    epochs: List<SleepEpoch>,
    startTimeMillis: Long,
    endTimeMillis: Long
): Int {
    val sortedEpochs = epochs.sortedBy { it.timestampMillis }
    var sleepMillis = 0L
    for (i in sortedEpochs.indices) {
        val epoch = sortedEpochs[i]
        if (epoch.stage == SleepStage.AWAKE) continue
        val epochStart = epoch.timestampMillis
        val nominalEnd = epochStart + EPOCH_DURATION_MS
        val boundary = when {
            i + 1 < sortedEpochs.size -> sortedEpochs[i + 1].timestampMillis
            endTimeMillis > epochStart -> endTimeMillis
            else -> nominalEnd
        }
        val contribution = (minOf(nominalEnd, boundary) - epochStart)
            .coerceIn(0L, EPOCH_DURATION_MS)
        sleepMillis += contribution
    }
    val spanMillis = (endTimeMillis - startTimeMillis).coerceAtLeast(0)
    val durationCapMinutes = ((spanMillis + 59_999L) / 60_000L).toInt()
    return ((sleepMillis / 60_000).toInt()).coerceIn(0, durationCapMinutes)
}

/**
 * Derives completed-session metrics from [epochs] over [[startTimeMillis], [endTimeMillis]).
 * Shared across live tracking completion, incomplete-night recovery, and session time editing (#144)
 * so reported metrics stay identical regardless of which path produced them.
 */
fun summarizeEpochsIntoSession(
    session: SleepSession,
    epochs: List<SleepEpoch>,
    endTimeMillis: Long,
    startTimeMillis: Long = session.startTimeMillis,
    coughCount: Int = session.coughEventCount,
    avgBrpm: Float? = session.avgBreathingRateBrpm,
    isPartial: Boolean = session.isPartial,
    targetSleepMinutes: Int = 480,
    oversleepThresholdMinutes: Int = 120
): SleepSession {
    val sortedEpochs = epochs.sortedBy { it.timestampMillis }
    // UNKNOWN means "asleep, stage not estimable" (F-1): it counts as sleep for
    // duration/debt/readiness, but never enters stage percentages below.
    val sleepEpochs = sortedEpochs.filter { it.stage != SleepStage.AWAKE }
    val deepEpochs = sortedEpochs.filter { it.stage == SleepStage.DEEP }
    val lightEpochs = sortedEpochs.filter { it.stage == SleepStage.LIGHT }
    val remEpochs = sortedEpochs.filter { it.stage == SleepStage.REM }

    val timeInBed = ((endTimeMillis - startTimeMillis) / 60_000).toInt().coerceAtLeast(0)
    val sleepDuration = timestampDerivedSleepDurationMinutes(sortedEpochs, startTimeMillis, endTimeMillis)
    val efficiency = if (timeInBed > 0) {
        (sleepDuration.toFloat() / timeInBed * 100).coerceIn(0f, 100f)
    } else 0f

    // Stage percentages are over epochs with an estimated stage only; an
    // all-UNKNOWN night reports 0/0/0 and is excluded from stage baselines.
    val knownSleepEpochs = deepEpochs.size + lightEpochs.size + remEpochs.size
    val deepPercent = if (knownSleepEpochs > 0) (deepEpochs.size.toFloat() / knownSleepEpochs * 100) else 0f
    val lightPercent = if (knownSleepEpochs > 0) (lightEpochs.size.toFloat() / knownSleepEpochs * 100) else 0f
    val remPercent = if (knownSleepEpochs > 0) (remEpochs.size.toFloat() / knownSleepEpochs * 100) else 0f

    var wakeEvents = 0
    for (i in 1 until sortedEpochs.size) {
        if (sortedEpochs[i].stage == SleepStage.AWAKE && sortedEpochs[i - 1].stage != SleepStage.AWAKE) {
            wakeEvents++
        }
    }

    val firstSleepEpoch = sortedEpochs.firstOrNull { it.stage != SleepStage.AWAKE }
    val onsetMinutes = if (firstSleepEpoch != null) {
        ((firstSleepEpoch.timestampMillis - startTimeMillis) / 60_000).toInt().coerceAtLeast(0)
    } else 0

    return session.copy(
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        sleepDurationMinutes = sleepDuration,
        timeInBedMinutes = timeInBed,
        sleepEfficiency = efficiency,
        sleepOnsetMinutes = onsetMinutes,
        wakeEvents = wakeEvents,
        deepSleepPercent = deepPercent,
        lightSleepPercent = lightPercent,
        remSleepPercent = remPercent,
        avgBreathingRateBrpm = avgBrpm,
        coughEventCount = coughCount,
        isCompleted = true,
        isPartial = isPartial,
        // SESS-03: only main-sleep sessions are compared against the full-night target.
        isOversleep = session.sessionType == SessionType.MAIN_SLEEP &&
            sleepDuration > (targetSleepMinutes + oversleepThresholdMinutes)
    )
}
