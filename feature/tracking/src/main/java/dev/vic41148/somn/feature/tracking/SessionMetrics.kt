package dev.vic41148.somn.feature.tracking

import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.EpochCorroborationSignal
import dev.vic41148.somn.core.domain.usecase.summarizeEpochsIntoSession
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService

internal const val EPOCH_DURATION_MS = dev.vic41148.somn.core.domain.usecase.EPOCH_DURATION_MS

private val adaptiveClassifier = AdaptiveStageClassifier()

/**
 * Applies per-night adaptive classification and plausibility post-processing
 * (3.1 / F04, 4.6 corroboration) to a newly finalized session's epochs, persisting
 * updated stages so the stored hypnogram, session aggregates, and score stay in sync.
 */
internal suspend fun finalizeEpochsAdaptively(
    sessionId: Long,
    epochs: List<SleepEpoch>,
    sleepRepository: SleepRepository,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS,
    audioEvents: List<AudioEvent> = emptyList(),
    breathingCorroboration: Map<Long, EpochCorroborationSignal> = emptyMap()
): List<SleepEpoch> {
    if (epochs.isEmpty()) return epochs
    val corroboration = AdaptiveStageClassifier.buildCorroborationMap(
        epochs = epochs,
        audioEvents = audioEvents,
        epochBreathing = breathingCorroboration
    )
    val result = adaptiveClassifier.finalizeTrackedEpochs(
        epochs = epochs,
        mode = mode,
        placement = placement,
        corroboration = corroboration
    )
    if (result.lowMovementSignal) {
        SleepTrackingService.reportLowMovementSignal(sessionId)
    }
    if (result.epochs != epochs) {
        sleepRepository.updateEpochs(result.epochs)
    }
    return result.epochs
}

/**
 * Accidental start/stop taps (sonar calibration never left, immediate Wake Up)
 * finalize into 0-minute "nights" that score ~30 from consistency/wake sub-scores
 * alone and poison baselines. Fewer than 2 epochs or under a minute of actual
 * sleep means nothing was measured: callers discard the row instead of
 * completing it, mirroring the diary/manual guards.
 */
internal fun isDiscardableShortSession(epochs: List<SleepEpoch>, completed: SleepSession): Boolean =
    epochs.size < 2 || completed.sleepDurationMinutes < 1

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
