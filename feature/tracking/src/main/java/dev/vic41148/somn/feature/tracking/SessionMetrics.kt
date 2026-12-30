package dev.vic41148.somn.feature.tracking

import android.content.Context
import dev.vic41148.somn.core.data.diagnostics.SensingDiagnosticLogStore
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.usecase.AdaptiveStageClassifier
import dev.vic41148.somn.core.domain.usecase.EpochCorroborationSignal
import dev.vic41148.somn.core.domain.usecase.ShadowThreeStateClassifier
import dev.vic41148.somn.core.domain.usecase.summarizeEpochsIntoSession
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService

internal const val EPOCH_DURATION_MS = dev.vic41148.somn.core.domain.usecase.EPOCH_DURATION_MS

private val adaptiveClassifier = AdaptiveStageClassifier()

/**
 * Applies per-night adaptive classification and plausibility post-processing
 * (3.1 / F04, 4.6 corroboration) to a newly finalized session's epochs, persisting
 * updated stages so the stored hypnogram, session aggregates, and score stay in sync.
 *
 * v0.2.9: also logs shadow-only vector settling gate + 3-state counts to
 * [SensingDiagnosticLogStore] without changing visible epochs or Room schema.
 */
internal suspend fun finalizeEpochsAdaptively(
    sessionId: Long,
    epochs: List<SleepEpoch>,
    sleepRepository: SleepRepository,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS,
    audioEvents: List<AudioEvent> = emptyList(),
    breathingCorroboration: Map<Long, EpochCorroborationSignal> = emptyMap(),
    diagnosticContext: Context? = null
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
    if (diagnosticContext != null) {
        runCatching {
            val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
            val threeState = ShadowThreeStateClassifier.classify(epochs, gate)
            SensingDiagnosticLogStore.append(
                context = diagnosticContext,
                sessionId = sessionId,
                eventType = "shadow_final",
                fields = mapOf(
                    "mode" to mode.name,
                    "placement" to placement.name,
                    "total_epochs" to epochs.size,
                    "scalar_low_movement" to result.lowMovementSignal,
                    "shadow_gate_passed" to gate.passed,
                    "shadow_settled_count" to gate.settledCount,
                    "shadow_excluded_count" to gate.excludedCount,
                    "shadow_p25_all" to gate.p25All,
                    "shadow_p25_settled" to gate.p25Settled,
                    "shadow_p90_settled" to gate.p90Settled,
                    "shadow_ratio" to gate.ratio,
                    "shadow_movement_epochs" to gate.movementEpochs,
                    "shadow_interior_bouts" to gate.interiorBouts,
                    "shadow_interior_movement_epochs" to gate.interiorMovementEpochs,
                    "shadow_3state_awake" to threeState.awakeEpochs,
                    "shadow_3state_restless" to threeState.restlessEpochs,
                    "shadow_3state_still" to threeState.stillEpochs
                )
            )
        }
    }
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
