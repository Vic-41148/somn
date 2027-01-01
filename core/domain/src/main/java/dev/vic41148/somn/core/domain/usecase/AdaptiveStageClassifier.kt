package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Per-epoch multimodal corroboration inputs (4.6): audio breathing regularity
 * and non-excluded snore/arousal bursts used inside [AdaptiveStageClassifier.postProcessStages].
 */
data class EpochCorroborationSignal(
    val timestampMillis: Long,
    val breathingRateBrpm: Float? = null,
    val breathingIntervalCv: Float? = null,
    val breathingConfidence: Float? = null,
    val hasSnoreOrArousalBurst: Boolean = false
)

data class AdaptiveClassificationResult(
    val epochs: List<SleepEpoch>,
    val lowMovementSignal: Boolean,
    val onsetMillis: Long?
)

/**
 * Result of the v0.2.9 shadow vector settling gate (Item 1.1). Shadow-only:
 * never controls visible scalar staging or `UNKNOWN` guards.
 */
data class ShadowVectorGateResult(
    val passed: Boolean,
    val settledCount: Int,
    val excludedCount: Int,
    val p25All: Float,
    val p25Settled: Float,
    val p90Settled: Float,
    val ratio: Float,
    val movementEpochs: Int,
    val interiorBouts: Int = 0,
    val interiorMovementEpochs: Int = 0
)

/**
 * Per-night adaptive sleep stage classifier and plausibility post-processor
 * (F04 / #204). Runs at session finalization over persisted epochs; live
 * Smart Wake continues using the causal [ClassifySleepStageUseCase].
 */
class AdaptiveStageClassifier {

    companion object {
        const val MIN_ADAPTIVE_EPOCHS = 10
        const val SETTLE_CONSECUTIVE_EPOCHS = 2
        const val SHADOW_GATE_MIN_SETTLED_EPOCHS = 240
        const val SHADOW_GATE_MIN_RATIO = 3.0f
        const val SHADOW_GATE_MIN_MOVEMENT_EPOCHS = 4
        const val SHADOW_GATE_MIN_INTERIOR_BOUTS = 4
        const val SHADOW_GATE_TAIL_TRIM_EPOCHS = 10
        const val SHADOW_GATE_BOUT_GAP_EPOCHS = 2
        const val SHADOW_MOVEMENT_MULTIPLIER = 4.0f
        const val SHADOW_TILT_DEG_THRESHOLD = 0.5f
        private const val SHADOW_VEC_FLOOR = 1e-6f

        private const val ACCEL_FLAT_IQR_FLOOR = 0.002f
        private const val ACCEL_FLAT_P75_FLOOR = 0.008f

        // Relative noise-floor guard (P1): a motionless phone's per-epoch
        // magnitudes are means of ~300 rectified samples, so by CLT they cluster
        // tightly around sigma * sqrt(2/pi) at ANY sensor noise level: p90/p25
        // ~= 1.09 and IQR/p50 ~= 0.06, with the maximum epoch over 960 epochs
        // only ~1.2x p25. (The per-sample rectified-Gaussian ratio of ~3.5 does
        // not survive averaging over an epoch.) The thresholds below sit far
        // above those stationary values; a night is only stationary if no
        // interior epoch stands out above its own resting floor either.
        private const val REL_NOISE_P90_P25_MAX = 1.5f
        private const val REL_NOISE_IQR_P50_MAX = 0.20f
        private const val REL_NOISE_SPIKE_MULTIPLIER = 3.0f
        private const val REL_NOISE_MIN_INTERIOR_SPIKES = 4
        private const val REL_NOISE_EDGE_TRIM_EPOCHS = 10
        private const val REL_EPS = 1e-6f
        private const val ACCEL_MIN_SPREAD = 0.01f
        private const val ACCEL_MIN_VAR_SPREAD = 0.005f
        private const val ACCEL_AWAKE_MAG = 0.15f

        private const val SONAR_FLAT_IQR_FLOOR = 0.05f
        private const val SONAR_FLAT_P75_FLOOR = 0.25f
        private const val SONAR_MIN_SPREAD = 0.25f
        private const val SONAR_MIN_VAR_SPREAD = 0.15f
        private const val SONAR_AWAKE_MAG = 3.5f

        private const val REL_AWAKE_MAG = 3.0f
        private const val REL_DEEP_MAG = 0.20f
        private const val REL_DEEP_VAR = 0.25f
        private const val REL_REM_MAG = 1.25f
        private const val REL_REM_VAR_MAX = 1.60f

        private const val ONSET_STILL_EPOCHS = 6 // 3 min at 30 s
        private const val EARLY_REM_SUPPRESS_MS = 55L * 60_000L
        private const val MIN_REM_RUN_EPOCHS = 4 // 2 min at 30 s
        private const val MIN_DEEP_RUN_EPOCHS = 30 // 15 min at 30 s
        private const val MICRO_AROUSAL_MAX_SLEEP_GAP = 10 // < 5 min at 30 s

        private val AROUSAL_EVENT_TYPES = setOf(
            AudioEventType.SNORE,
            AudioEventType.COUGH,
            AudioEventType.MOVEMENT,
            AudioEventType.TALK
        )

        /**
         * Combines per-epoch breathing signals with non-excluded audio events overlapping
         * each 30-second epoch window (4.6). Events marked `excludedFromStats` are ignored.
         */
        fun buildCorroborationMap(
            epochs: List<SleepEpoch>,
            audioEvents: List<AudioEvent>,
            epochBreathing: Map<Long, EpochCorroborationSignal> = emptyMap()
        ): Map<Long, EpochCorroborationSignal> {
            val activeEvents = audioEvents.filter {
                !it.excludedFromStats && it.type in AROUSAL_EVENT_TYPES
            }
            if (activeEvents.isEmpty() && epochBreathing.isEmpty()) return emptyMap()
            val out = mutableMapOf<Long, EpochCorroborationSignal>()
            for (epoch in epochs) {
                val epochStart = epoch.timestampMillis
                val epochEnd = epochStart + EPOCH_DURATION_MS
                val base = epochBreathing[epochStart]
                val hasBurst = base?.hasSnoreOrArousalBurst == true || activeEvents.any { ev ->
                    val evEnd = ev.timestampMillis + ev.durationSeconds * 1_000L
                    ev.timestampMillis < epochEnd && evEnd > epochStart
                }
                if (base != null || hasBurst) {
                    out[epochStart] = EpochCorroborationSignal(
                        timestampMillis = epochStart,
                        breathingRateBrpm = base?.breathingRateBrpm,
                        breathingIntervalCv = base?.breathingIntervalCv,
                        breathingConfidence = base?.breathingConfidence,
                        hasSnoreOrArousalBurst = hasBurst
                    )
                }
            }
            return out
        }

        /** Non-awake epochs become UNKNOWN (asleep, stage not estimable); AWAKE and lift markers stay AWAKE. */
        fun asStagesNotEstimated(epochs: List<SleepEpoch>): List<SleepEpoch> =
            epochs.map { epoch ->
                if (epoch.stage == SleepStage.AWAKE || isLiftMarkerEpoch(epoch)) {
                    epoch.copy(stage = SleepStage.AWAKE)
                } else {
                    epoch.copy(stage = SleepStage.UNKNOWN)
                }
            }

        /**
         * Same flat-signal guard as [classifyAdaptive], for retroactive display checks.
         * The absolute floor plus, for accelerometer mode only, the relative
         * noise-floor guard: sonar magnitudes are calibration z-scores (they can
         * be at or below zero), so ratios against their own p25 are meaningless.
         */
        fun isFlatMovementSignal(
            epochs: List<SleepEpoch>,
            mode: TrackingMode = TrackingMode.ACCELEROMETER,
            placement: PhonePlacement = PhonePlacement.MATTRESS
        ): Boolean {
            if (epochs.size < MIN_ADAPTIVE_EPOCHS) return false
            val scale = if (mode == TrackingMode.SONAR) 1.0f else placement.restFloorScale
            val mags = epochs.map { it.movementMagnitude }.sorted()
            val magFloor = percentile(mags, 0.25f)
            val magP75 = percentile(mags, 0.75f)
            val flatIqrFloor = (if (mode == TrackingMode.SONAR) SONAR_FLAT_IQR_FLOOR else ACCEL_FLAT_IQR_FLOOR) * scale
            val flatP75Floor = (if (mode == TrackingMode.SONAR) SONAR_FLAT_P75_FLOOR else ACCEL_FLAT_P75_FLOOR) * scale
            val absoluteFlat = (magP75 - magFloor) < flatIqrFloor && magP75 < flatP75Floor
            return absoluteFlat ||
                (mode != TrackingMode.SONAR && hasNoMovementAboveNoiseFloor(epochs, mags))
        }

        /**
         * True when scalar magnitudes never stand out above the night's own resting
         * floor: the distribution is as tight as stationary Gaussian epoch means
         * (see [REL_NOISE_P90_P25_MAX]) AND fewer than
         * [REL_NOISE_MIN_INTERIOR_SPIKES] interior epochs exceed
         * [REL_NOISE_SPIKE_MULTIPLIER] x p25. Sparse real turns move neither p90
         * nor the IQR, so the interior-spike count is what rescues a quiet night
         * with genuine turns; placement handling at both edges is trimmed.
         */
        private fun hasNoMovementAboveNoiseFloor(
            epochs: List<SleepEpoch>,
            sortedMags: List<Float>
        ): Boolean {
            val magFloor = max(percentile(sortedMags, 0.25f), REL_EPS)
            if (percentile(sortedMags, 0.90f) / magFloor >= REL_NOISE_P90_P25_MAX) return false
            val magP50 = max(percentile(sortedMags, 0.50f), REL_EPS)
            val relativeIqr = (percentile(sortedMags, 0.75f) - percentile(sortedMags, 0.25f)) / magP50
            if (relativeIqr >= REL_NOISE_IQR_P50_MAX) return false
            val chronological = epochs.sortedBy { it.timestampMillis }
            val interior = if (chronological.size > 2 * REL_NOISE_EDGE_TRIM_EPOCHS) {
                chronological.drop(REL_NOISE_EDGE_TRIM_EPOCHS).dropLast(REL_NOISE_EDGE_TRIM_EPOCHS)
            } else {
                chronological
            }
            val spikeThreshold = REL_NOISE_SPIKE_MULTIPLIER * magFloor
            val interiorSpikes = interior.count { it.movementMagnitude > spikeThreshold }
            return interiorSpikes < REL_NOISE_MIN_INTERIOR_SPIKES
        }

        /**
         * True when stages must not be presented as estimated: either the flat-signal
         * guard fires on these epochs (retroactive for pre-F-1 100%-LIGHT sessions) or
         * every non-awake epoch is already UNKNOWN.
         */
        fun stagesNotEstimated(
            epochs: List<SleepEpoch>,
            mode: TrackingMode = TrackingMode.ACCELEROMETER,
            placement: PhonePlacement = PhonePlacement.MATTRESS
        ): Boolean {
            if (epochs.isEmpty()) return false
            if (isFlatMovementSignal(epochs, mode, placement)) return true
            val nonAwake = epochs.filter { it.stage != SleepStage.AWAKE }
            return nonAwake.isNotEmpty() && nonAwake.all { it.stage == SleepStage.UNKNOWN }
        }

        /**
         * v0.2.9 Item 1.1 shadow-only vector settling gate (matches `somn_final_checks.py`).
         * Never gates visible scalar staging or `UNKNOWN` guards.
         */
        fun evaluateShadowVectorSettlingGate(epochs: List<SleepEpoch>): ShadowVectorGateResult {
            val sorted = epochs.sortedBy { it.timestampMillis }
            val nonNullValues = sorted.mapNotNull { it.vecRms?.takeIf(Float::isFinite) }.sorted()
            if (nonNullValues.isEmpty()) {
                return ShadowVectorGateResult(
                    passed = false,
                    settledCount = 0,
                    excludedCount = sorted.size,
                    p25All = 0f,
                    p25Settled = 0f,
                    p90Settled = 0f,
                    ratio = 0f,
                    movementEpochs = 0
                )
            }
            val p25All = percentile(nonNullValues, 0.25f)
            val settleThreshold = SHADOW_MOVEMENT_MULTIPLIER * max(p25All, SHADOW_VEC_FLOOR)

            val settledEpochs = ArrayList<SleepEpoch>(sorted.size)
            var settled = false
            var consecutiveQuiet = 0
            for (epoch in sorted) {
                val v = epoch.vecRms?.takeIf(Float::isFinite)
                if (v == null) {
                    settled = false
                    consecutiveQuiet = 0
                    continue
                }
                if (!settled) {
                    if (v <= settleThreshold) {
                        consecutiveQuiet++
                        settled = consecutiveQuiet >= SETTLE_CONSECUTIVE_EPOCHS
                    } else {
                        consecutiveQuiet = 0
                    }
                }
                if (settled) {
                    settledEpochs.add(epoch)
                }
            }
            val excludedCount = sorted.size - settledEpochs.size
            if (settledEpochs.size < 2) {
                return ShadowVectorGateResult(
                    passed = false,
                    settledCount = settledEpochs.size,
                    excludedCount = excludedCount,
                    p25All = p25All,
                    p25Settled = 0f,
                    p90Settled = 0f,
                    ratio = 0f,
                    movementEpochs = 0
                )
            }
            val settledSorted = settledEpochs.map { it.vecRms!! }.sorted()
            val p25Settled = percentile(settledSorted, 0.25f)
            val p90Settled = percentile(settledSorted, 0.90f)
            val denom = max(p25Settled, SHADOW_VEC_FLOOR)
            val ratio = p90Settled / denom
            val movementThreshold = SHADOW_MOVEMENT_MULTIPLIER * denom
            val movementEpochs = settledEpochs.count { epoch ->
                epoch.vecRms!! > movementThreshold ||
                    (epoch.deltaThetaMaxDeg?.takeIf(Float::isFinite) ?: 0f) > SHADOW_TILT_DEG_THRESHOLD
            }
            val interiorEpochs = if (settledEpochs.size > 2 * SHADOW_GATE_TAIL_TRIM_EPOCHS) {
                settledEpochs.dropLast(SHADOW_GATE_TAIL_TRIM_EPOCHS)
            } else {
                settledEpochs
            }
            var interiorMovementEpochs = 0
            var interiorBouts = 0
            var lastMoveIdx = -1
            var interiorMaxVec = 0f
            var interiorMaxTiltDeg = 0f
            for (idx in interiorEpochs.indices) {
                val epoch = interiorEpochs[idx]
                val v = epoch.vecRms!!
                val tilt = epoch.deltaThetaMaxDeg?.takeIf(Float::isFinite) ?: 0f
                if (v > interiorMaxVec) interiorMaxVec = v
                if (tilt > interiorMaxTiltDeg) interiorMaxTiltDeg = tilt
                if (v > movementThreshold || tilt > SHADOW_TILT_DEG_THRESHOLD) {
                    interiorMovementEpochs++
                    if (lastMoveIdx < 0 || idx - lastMoveIdx > SHADOW_GATE_BOUT_GAP_EPOCHS) {
                        interiorBouts++
                    }
                    lastMoveIdx = idx
                }
            }
            val interiorMaxRatio = interiorMaxVec / denom
            val passed = settledEpochs.size >= SHADOW_GATE_MIN_SETTLED_EPOCHS &&
                interiorBouts >= SHADOW_GATE_MIN_INTERIOR_BOUTS &&
                interiorMovementEpochs >= SHADOW_GATE_MIN_MOVEMENT_EPOCHS &&
                (interiorMaxRatio >= SHADOW_GATE_MIN_RATIO || interiorMaxTiltDeg > SHADOW_TILT_DEG_THRESHOLD)
            return ShadowVectorGateResult(
                passed = passed,
                settledCount = settledEpochs.size,
                excludedCount = excludedCount,
                p25All = p25All,
                p25Settled = p25Settled,
                p90Settled = p90Settled,
                ratio = ratio,
                movementEpochs = movementEpochs,
                interiorBouts = interiorBouts,
                interiorMovementEpochs = interiorMovementEpochs
            )
        }

        private fun percentile(sorted: List<Float>, p: Float): Float {
            if (sorted.isEmpty()) return 0f
            if (sorted.size == 1) return sorted[0]
            val index = (p.coerceIn(0f, 1f)) * (sorted.size - 1)
            val lo = floor(index).toInt()
            val hi = ceil(index).toInt()
            if (lo == hi) return sorted[lo]
            val frac = index - lo
            return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
        }
    }

    /**
     * Finalizes a newly recorded session's epochs using per-night percentile
     * normalization followed by physiological plausibility post-processing.
     */
    fun finalizeTrackedEpochs(
        epochs: List<SleepEpoch>,
        mode: TrackingMode = TrackingMode.ACCELEROMETER,
        placement: PhonePlacement = PhonePlacement.MATTRESS,
        corroboration: Map<Long, EpochCorroborationSignal> = emptyMap()
    ): AdaptiveClassificationResult {
        val adaptive = classifyAdaptive(epochs, mode, placement)
        if (adaptive.lowMovementSignal) return adaptive
        val onset = adaptive.onsetMillis ?: detectOnsetMillis(adaptive.epochs)
        val processed = postProcessStages(
            epochs = adaptive.epochs,
            onsetMillis = onset,
            corroboration = corroboration
        )
        return adaptive.copy(epochs = processed, onsetMillis = onset)
    }

    /**
     * Classifies epochs relative to the night's own movement distribution so
     * damped mattresses and phones do not saturate at 99-100% DEEP.
     */
    fun classifyAdaptive(
        epochs: List<SleepEpoch>,
        mode: TrackingMode = TrackingMode.ACCELEROMETER,
        placement: PhonePlacement = PhonePlacement.MATTRESS
    ): AdaptiveClassificationResult {
        if (epochs.size < MIN_ADAPTIVE_EPOCHS) {
            return AdaptiveClassificationResult(
                epochs = epochs,
                lowMovementSignal = false,
                onsetMillis = detectOnsetMillis(epochs)
            )
        }

        val scale = if (mode == TrackingMode.SONAR) 1.0f else placement.restFloorScale
        val mags = epochs.map { it.movementMagnitude }.sorted()
        val vars = epochs.map { it.movementVariability }.sorted()

        val magFloor = percentile(mags, 0.25f)
        val magP75 = percentile(mags, 0.75f)
        val rawIqr = magP75 - magFloor

        val flatIqrFloor = (if (mode == TrackingMode.SONAR) SONAR_FLAT_IQR_FLOOR else ACCEL_FLAT_IQR_FLOOR) * scale
        val flatP75Floor = (if (mode == TrackingMode.SONAR) SONAR_FLAT_P75_FLOOR else ACCEL_FLAT_P75_FLOOR) * scale

        val absoluteFlat = rawIqr < flatIqrFloor && magP75 < flatP75Floor
        val relativeFlat = mode != TrackingMode.SONAR && hasNoMovementAboveNoiseFloor(epochs, mags)
        if (absoluteFlat || relativeFlat) {
            // F-1: a flat night is "asleep, stage not estimable", never a fake
            // 100% LIGHT result. AWAKE epochs stay AWAKE; UNKNOWN still counts
            // as sleep for duration/debt/readiness downstream.
            return AdaptiveClassificationResult(
                epochs = asStagesNotEstimated(epochs),
                lowMovementSignal = true,
                onsetMillis = null
            )
        }

        val minSpread = (if (mode == TrackingMode.SONAR) SONAR_MIN_SPREAD else ACCEL_MIN_SPREAD) * scale
        val minVarSpread = (if (mode == TrackingMode.SONAR) SONAR_MIN_VAR_SPREAD else ACCEL_MIN_VAR_SPREAD) * scale
        val magSpread = max(rawIqr, minSpread)

        val varFloor = percentile(vars, 0.25f)
        val varSpread = max(percentile(vars, 0.75f) - varFloor, minVarSpread)
        val awakeAbs = if (mode == TrackingMode.SONAR) SONAR_AWAKE_MAG else ACCEL_AWAKE_MAG * scale

        val classified = epochs.map { epoch ->
            val relMag = (epoch.movementMagnitude - magFloor) / magSpread
            val relVar = (epoch.movementVariability - varFloor) / varSpread
            val stage = when {
                isLiftMarkerEpoch(epoch) -> SleepStage.AWAKE
                epoch.movementMagnitude >= awakeAbs || relMag >= REL_AWAKE_MAG -> SleepStage.AWAKE
                relMag <= REL_DEEP_MAG && relVar <= REL_DEEP_VAR -> SleepStage.DEEP
                relMag <= REL_REM_MAG && relVar > REL_DEEP_VAR && relVar <= REL_REM_VAR_MAX -> SleepStage.REM
                else -> SleepStage.LIGHT
            }
            epoch.copy(stage = stage)
        }

        return AdaptiveClassificationResult(
            epochs = classified,
            lowMovementSignal = false,
            onsetMillis = detectOnsetMillis(classified)
        )
    }

    /**
     * Enforces basic physiological continuity rules over a session's epoch
     * sequence without mutating timestamps or movement values.
     */
    fun postProcessStages(
        epochs: List<SleepEpoch>,
        onsetMillis: Long? = null,
        corroboration: Map<Long, EpochCorroborationSignal> = emptyMap()
    ): List<SleepEpoch> {
        if (epochs.isEmpty()) return epochs
        val stages = epochs.map { it.stage }.toMutableList()
        val resolvedOnset = onsetMillis ?: detectOnsetMillis(epochs)

        // 0. Multimodal corroboration (4.6): snore/arousal bursts pull DEEP -> LIGHT;
        // slow steady breathing reinforces DEEP; irregular breathing + stillness supports REM.
        if (corroboration.isNotEmpty()) {
            val earlyRemEnd = resolvedOnset?.plus(EARLY_REM_SUPPRESS_MS)
            for (i in epochs.indices) {
                val ts = epochs[i].timestampMillis
                val sig = corroboration[ts] ?: continue
                if (sig.hasSnoreOrArousalBurst && stages[i] == SleepStage.DEEP) {
                    stages[i] = SleepStage.LIGHT
                    continue
                }
                val afterOnset = resolvedOnset == null || ts >= resolvedOnset
                if (afterOnset && stages[i] == SleepStage.LIGHT && !sig.hasSnoreOrArousalBurst) {
                    val brpm = sig.breathingRateBrpm
                    val cv = sig.breathingIntervalCv
                    val conf = sig.breathingConfidence
                    val neighborDeep = (i > 0 && stages[i - 1] == SleepStage.DEEP) ||
                        (i < stages.lastIndex && stages[i + 1] == SleepStage.DEEP)
                    val steadyDeep = brpm != null && brpm in 8f..15f &&
                        cv != null && cv <= 0.12f &&
                        conf != null && conf >= 0.55f &&
                        (epochs[i].movementMagnitude <= 0.06f || neighborDeep)
                    val remAllowed = earlyRemEnd == null || ts >= earlyRemEnd
                    val irregularRem = remAllowed &&
                        cv != null && cv >= 0.22f &&
                        conf != null && conf >= 0.45f &&
                        epochs[i].movementMagnitude <= 0.08f
                    if (steadyDeep) {
                        stages[i] = SleepStage.DEEP
                    } else if (irregularRem) {
                        stages[i] = SleepStage.REM
                    }
                }
            }
        }

        // 1. Pre-onset epochs cannot be DEEP; suppress spurious REM in the first 55 min.
        if (resolvedOnset != null) {
            val earlyRemEnd = resolvedOnset + EARLY_REM_SUPPRESS_MS
            for (i in epochs.indices) {
                val ts = epochs[i].timestampMillis
                if (ts < resolvedOnset && stages[i] == SleepStage.DEEP) {
                    stages[i] = SleepStage.LIGHT
                } else if (ts in resolvedOnset until earlyRemEnd && stages[i] == SleepStage.REM) {
                    stages[i] = SleepStage.LIGHT
                }
            }
        }

        // 2. Require >= 60 s (2 epochs) for isolated AWAKE runs inside sleep, except
        // physical lift-marker epochs which represent a discrete phone pickup/motion.
        replaceIsolatedRuns(
            stages,
            target = SleepStage.AWAKE,
            maxLen = 1,
            replacement = SleepStage.LIGHT,
            preserve = { idx -> isLiftMarkerEpoch(epochs[idx]) }
        )

        // 3. Bridge sleep gaps < 5 min strictly between sustained AWAKE (>= 2 epochs) blocks.
        bridgeMicroArousalGaps(stages)

        // 4. Merge short REM bursts (< 2 min) into LIGHT.
        replaceShortRuns(stages, target = SleepStage.REM, minLen = MIN_REM_RUN_EPOCHS, replacement = SleepStage.LIGHT)

        // 5. Demote short DEEP fragments (< 15 min) to LIGHT.
        replaceShortRuns(stages, target = SleepStage.DEEP, minLen = MIN_DEEP_RUN_EPOCHS, replacement = SleepStage.LIGHT)

        return epochs.mapIndexed { index, epoch -> epoch.copy(stage = stages[index]) }
    }

    internal fun detectOnsetMillis(epochs: List<SleepEpoch>): Long? {
        var stillRun = 0
        for (i in epochs.indices) {
            if (epochs[i].stage != SleepStage.AWAKE && epochs[i].stage != SleepStage.UNKNOWN) {
                stillRun++
                if (stillRun >= ONSET_STILL_EPOCHS) {
                    return epochs[i - ONSET_STILL_EPOCHS + 1].timestampMillis
                }
            } else {
                stillRun = 0
            }
        }
        return null
    }

    private fun replaceIsolatedRuns(
        stages: MutableList<SleepStage>,
        target: SleepStage,
        maxLen: Int,
        replacement: SleepStage,
        preserve: (Int) -> Boolean = { false }
    ) {
        var i = 0
        while (i < stages.size) {
            if (stages[i] != target) {
                i++
                continue
            }
            var end = i
            while (end < stages.size && stages[end] == target) end++
            val len = end - i
            val hasSleepBefore = i > 0 && stages[i - 1] != target
            val hasSleepAfter = end < stages.size && stages[end] != target
            if (len <= maxLen && hasSleepBefore && hasSleepAfter && (i until end).none(preserve)) {
                for (k in i until end) stages[k] = replacement
            }
            i = end
        }
    }

    private fun bridgeMicroArousalGaps(stages: MutableList<SleepStage>) {
        val runs = mutableListOf<Triple<SleepStage, Int, Int>>()
        var i = 0
        while (i < stages.size) {
            var end = i
            while (end < stages.size && (stages[end] == SleepStage.AWAKE) == (stages[i] == SleepStage.AWAKE)) {
                end++
            }
            runs.add(Triple(if (stages[i] == SleepStage.AWAKE) SleepStage.AWAKE else SleepStage.LIGHT, i, end))
            i = end
        }
        for (idx in 1 until runs.lastIndex) {
            val (kind, start, end) = runs[idx]
            val prev = runs[idx - 1]
            val next = runs[idx + 1]
            if (kind != SleepStage.AWAKE &&
                (end - start) < MICRO_AROUSAL_MAX_SLEEP_GAP &&
                prev.first == SleepStage.AWAKE && (prev.third - prev.second) >= 2 &&
                next.first == SleepStage.AWAKE && (next.third - next.second) >= 2
            ) {
                for (k in start until end) stages[k] = SleepStage.AWAKE
            }
        }
    }

    private fun replaceShortRuns(
        stages: MutableList<SleepStage>,
        target: SleepStage,
        minLen: Int,
        replacement: SleepStage
    ) {
        var i = 0
        while (i < stages.size) {
            if (stages[i] != target) {
                i++
                continue
            }
            var end = i
            while (end < stages.size && stages[end] == target) end++
            if ((end - i) < minLen) {
                for (k in i until end) stages[k] = replacement
            }
            i = end
        }
    }

}
