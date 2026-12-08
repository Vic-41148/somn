package dev.vic41148.somn.feature.tracking

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage

/** Mirrors the ~30s epoch-write cadence in [SleepTrackingService]'s collectors (REL-02 heartbeat). */
internal const val EPOCH_DURATION_MS = 30_000L

/**
 * Derives final session metrics from recorded epochs. A normal user-initiated stop, the
 * REL-02 incomplete-session recovery and the F15 notification-stop finalization all share it,
 * so the reported numbers stay identical no matter which path ended the night.
 */
internal fun buildCompletedSession(
    session: SleepSession,
    epochs: List<SleepEpoch>,
    coughCount: Int,
    endTimeMillis: Long,
    avgBrpm: Float?,
    isPartial: Boolean,
    targetSleepMinutes: Int,
    oversleepThresholdMinutes: Int
): SleepSession {
    val sleepEpochs = epochs.filter { it.stage != SleepStage.AWAKE }
    val deepEpochs = epochs.filter { it.stage == SleepStage.DEEP }
    val lightEpochs = epochs.filter { it.stage == SleepStage.LIGHT }
    val remEpochs = epochs.filter { it.stage == SleepStage.REM }

    // The time in bed from the wall clock
    val timeInBed = ((endTimeMillis - session.startTimeMillis) / 60_000).toInt()

    // Sleep duration: each epoch covers a 30-second window from its timestamp
    val sleepDuration = if (sleepEpochs.isNotEmpty()) {
        (sleepEpochs.size * EPOCH_DURATION_MS / 60_000).toInt()
    } else {
        0
    }

    // Efficiency: sleep duration / time in bed, clamped to 0-100%
    val efficiency = if (timeInBed > 0) {
        (sleepDuration.toFloat() / timeInBed * 100).coerceIn(0f, 100f)
    } else 0f

    // Sleep stage percentages (relative to total sleep epochs, not all epochs)
    val totalSleepEpochs = sleepEpochs.size
    val deepPercent = if (totalSleepEpochs > 0) (deepEpochs.size.toFloat() / totalSleepEpochs * 100) else 0f
    val lightPercent = if (totalSleepEpochs > 0) (lightEpochs.size.toFloat() / totalSleepEpochs * 100) else 0f
    val remPercent = if (totalSleepEpochs > 0) (remEpochs.size.toFloat() / totalSleepEpochs * 100) else 0f

    // Count wake events (transitions from sleep to awake)
    var wakeEvents = 0
    for (i in 1 until epochs.size) {
        if (epochs[i].stage == SleepStage.AWAKE && epochs[i - 1].stage != SleepStage.AWAKE) {
            wakeEvents++
        }
    }

    // Sleep onset: time to first non-awake epoch
    val firstSleepEpoch = epochs.firstOrNull { it.stage != SleepStage.AWAKE }
    val onsetMinutes = if (firstSleepEpoch != null) {
        ((firstSleepEpoch.timestampMillis - session.startTimeMillis) / 60_000).toInt()
    } else 0

    return session.copy(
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
        // SESS-03: only main-sleep sessions are compared against the full-night target,
        // a long nap/commute session is not "oversleep" against a nightly baseline.
        isOversleep = session.sessionType == SessionType.MAIN_SLEEP &&
            sleepDuration > (targetSleepMinutes + oversleepThresholdMinutes)
    )
}
