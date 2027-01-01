package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode

/** Minimum fraction of non-awake epochs that must have an estimated stage for efficiency display. */
const val MIN_KNOWN_NON_AWAKE_COVERAGE = 0.80f

/**
 * True when sleep efficiency must be presented as not estimated:
 * - Only applies to sessions that have recorded epochs (manual, diary, and imported sessions
 *   with no epochs keep their existing behavior).
 * - True when [AdaptiveStageClassifier.stagesNotEstimated] fires (covers all-UNKNOWN flat nights
 *   and pre-v0.2.7 all-LIGHT flat nights).
 * - True when all recorded epochs are AWAKE (totalNonAwake == 0, guarding 0f / 0f NaN).
 * - True when knownNonAwake / totalNonAwake < [MIN_KNOWN_NON_AWAKE_COVERAGE].
 */
fun efficiencyNotEstimated(
    epochs: List<SleepEpoch>,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS
): Boolean {
    if (epochs.isEmpty()) return false
    if (AdaptiveStageClassifier.stagesNotEstimated(epochs, mode, placement)) return true
    val totalNonAwake = epochs.count { it.stage != SleepStage.AWAKE }
    if (totalNonAwake == 0) return true
    val knownNonAwake = epochs.count {
        it.stage == SleepStage.DEEP || it.stage == SleepStage.LIGHT || it.stage == SleepStage.REM
    }
    return (knownNonAwake.toFloat() / totalNonAwake.toFloat()) < MIN_KNOWN_NON_AWAKE_COVERAGE
}

/**
 * True when [CalculateSleepScoreUseCase] should include the Efficiency (0.20)
 * and Deep Sleep % (0.20) subscores.
 * - Tracked sessions (with epochs): true unless [efficiencyNotEstimated] flags
 *   flat/unestimated epochs for the given [mode] and [placement].
 * - Epoch-less sessions (manual, diary, imported): true only when the session
 *   carries estimated stages ([SleepSession.hasEstimatedStages]); manual entries
 *   have 0% stages by construction and must not be penalized for missing deep
 *   sleep or blamed for it in score explanations.
 */
fun scoreIncludesEfficiencyAndStages(
    session: SleepSession,
    epochs: List<SleepEpoch>,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS
): Boolean = if (epochs.isNotEmpty()) {
    !efficiencyNotEstimated(epochs, mode, placement)
} else {
    session.hasEstimatedStages()
}

/**
 * Lightweight check used where full epoch lists are not loaded (widgets, Trends, Reports,
 * History, CSV/JSON/PDF summaries). Manual, diary, and imported sessions have [hasEpochs] = false
 * and keep their existing efficiency behavior.
 */
fun SleepSession.hasUnestimatedEfficiency(hasEpochs: Boolean): Boolean =
    hasEpochs && !hasEstimatedStages()

/**
 * True when a session has enough signal to compute and display a composite
 * overnight sleep score:
 * - Non-overnight types (`NAP`, historical `COMMUTE`) never get an overnight score.
 * - Tracked sessions (with recorded epochs) whose stages/efficiency are not estimated
 *   ([efficiencyNotEstimated]) get no score (`0` / hidden ring) — otherwise a flat
 *   night with 0 wake events and thin history would display a misleading 100.
 * - Manual, diary, and imported sessions (no epochs) keep their existing scoring.
 */
fun shouldComputeOvernightScore(
    session: SleepSession,
    epochs: List<SleepEpoch>,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS
): Boolean =
    session.sessionType.isOvernightScored() &&
        !(epochs.isNotEmpty() && efficiencyNotEstimated(epochs, mode, placement))

/** Pre-formatted display strings shared by Morning Review, Home, and Session Detail. */
data class SessionDisplayMetrics(
    val stagesNotEstimated: Boolean,
    val efficiencyNotEstimated: Boolean,
    val efficiencyText: String,
    val deepText: String,
    val remText: String,
    val lightText: String,
    val onsetNotEstimated: Boolean = efficiencyNotEstimated
)

fun sessionDisplayMetrics(
    session: SleepSession,
    epochs: List<SleepEpoch>,
    efficiencyPercentOverride: Int? = null,
    mode: TrackingMode = TrackingMode.ACCELEROMETER,
    placement: PhonePlacement = PhonePlacement.MATTRESS
): SessionDisplayMetrics {
    val stagesHidden = AdaptiveStageClassifier.stagesNotEstimated(epochs, mode, placement) || !session.hasEstimatedStages()
    val efficiencyHidden = efficiencyNotEstimated(epochs, mode, placement)
    val effPct = efficiencyPercentOverride ?: session.sleepEfficiency.toInt()
    return SessionDisplayMetrics(
        stagesNotEstimated = stagesHidden,
        efficiencyNotEstimated = efficiencyHidden,
        efficiencyText = if (efficiencyHidden) "—" else "$effPct%",
        deepText = if (stagesHidden) "—" else "${session.deepSleepPercent.toInt()}%",
        remText = if (stagesHidden) "—" else "${session.remSleepPercent.toInt()}%",
        lightText = if (stagesHidden) "—" else "${session.lightSleepPercent.toInt()}%",
        onsetNotEstimated = efficiencyHidden
    )
}
