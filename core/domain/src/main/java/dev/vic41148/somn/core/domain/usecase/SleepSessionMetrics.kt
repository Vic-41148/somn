package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage

/** Mirrors the ~30s epoch-write cadence in sleep tracking collectors (REL-02 heartbeat). */
const val EPOCH_DURATION_MS = 30_000L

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
    val sleepEpochs = epochs.filter { it.stage != SleepStage.AWAKE }
    val deepEpochs = epochs.filter { it.stage == SleepStage.DEEP }
    val lightEpochs = epochs.filter { it.stage == SleepStage.LIGHT }
    val remEpochs = epochs.filter { it.stage == SleepStage.REM }

    val timeInBed = ((endTimeMillis - startTimeMillis) / 60_000).toInt().coerceAtLeast(0)
    val sleepDuration = if (sleepEpochs.isNotEmpty()) {
        (sleepEpochs.size * EPOCH_DURATION_MS / 60_000).toInt()
    } else {
        0
    }
    val efficiency = if (timeInBed > 0) {
        (sleepDuration.toFloat() / timeInBed * 100).coerceIn(0f, 100f)
    } else 0f

    val totalSleepEpochs = sleepEpochs.size
    val deepPercent = if (totalSleepEpochs > 0) (deepEpochs.size.toFloat() / totalSleepEpochs * 100) else 0f
    val lightPercent = if (totalSleepEpochs > 0) (lightEpochs.size.toFloat() / totalSleepEpochs * 100) else 0f
    val remPercent = if (totalSleepEpochs > 0) (remEpochs.size.toFloat() / totalSleepEpochs * 100) else 0f

    var wakeEvents = 0
    for (i in 1 until epochs.size) {
        if (epochs[i].stage == SleepStage.AWAKE && epochs[i - 1].stage != SleepStage.AWAKE) {
            wakeEvents++
        }
    }

    val firstSleepEpoch = epochs.firstOrNull { it.stage != SleepStage.AWAKE }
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
