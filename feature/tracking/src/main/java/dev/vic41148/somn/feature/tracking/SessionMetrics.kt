package dev.vic41148.somn.feature.tracking

import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.summarizeEpochsIntoSession

internal const val EPOCH_DURATION_MS = dev.vic41148.somn.core.domain.usecase.EPOCH_DURATION_MS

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
): SleepSession = summarizeEpochsIntoSession(
    session = session,
    epochs = epochs,
    endTimeMillis = endTimeMillis,
    coughCount = coughCount,
    avgBrpm = avgBrpm,
    isPartial = isPartial,
    targetSleepMinutes = targetSleepMinutes,
    oversleepThresholdMinutes = oversleepThresholdMinutes
)
