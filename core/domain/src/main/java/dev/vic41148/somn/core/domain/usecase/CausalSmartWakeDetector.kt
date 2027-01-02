package dev.vic41148.somn.core.domain.usecase

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Per-epoch output from the shadow-only [CausalSmartWakeDetector] (v0.2.9 Item 1.3).
 */
data class CausalWakeDecision(
    val settled: Boolean,
    val ready: Boolean,
    val isMovement: Boolean,
    val baselineP25: Float?,
    val fired2of4: Boolean,
    val fired6of8: Boolean,
    val inWakeWindow: Boolean
)

/**
 * Aggregated diagnostic summary for a session, written to the app-private
 * sensing diagnostic log (zero effect on live Smart Wake).
 */
data class CausalWakeSummary(
    val epochsSeen: Int,
    val settledAtMillis: Long?,
    val readyAtMillis: Long?,
    val readyEpochs: Int,
    val epochsFired2of4: Int,
    val epochsFired6of8: Int,
    val wakeWindowEpochs: Int,
    val firstWindowFire2of4Millis: Long?,
    val firstWindowFire6of8Millis: Long?,
    val windowFires2of4: Int,
    val windowFires6of8: Int
)

/**
 * Pure Kotlin, strictly causal shadow detector for Smart Wake trials (v0.2.9 Item 1.3).
 * Never alters live [SmartAlarmUseCase.shouldWakeEarly].
 *
 * Settling uses a 10-epoch stability rule (`max / max(min, 1e-6) < 1.5`); nulls clear the
 * settling window before settling. Once settled, a `null`/non-finite `vecRms` (lift) row
 * counts as movement, keeps `settled` and the baseline intact, and is NOT appended to the
 * baseline history. Baseline p25 uses strictly past epochs (trailing 60, minimum 40).
 */
class CausalSmartWakeDetector {

    companion object {
        const val SETTLE_WINDOW_EPOCHS = 10
        const val SETTLE_MAX_MIN_RATIO = 1.5f
        const val MIN_BASELINE_EPOCHS = 40
        const val TRAILING_BASELINE_EPOCHS = 60
        const val MOVEMENT_MULTIPLIER = 4.0f
        const val TILT_DEG_THRESHOLD = 0.5f
        private const val VEC_FLOOR = 1e-6f
    }

    private var settled = false
    private val settleWindow = ArrayDeque<Float>(SETTLE_WINDOW_EPOCHS)
    private val baselineHistory = ArrayDeque<Float>(TRAILING_BASELINE_EPOCHS)
    private val recentMovement = ArrayDeque<Boolean>(8)

    private var epochsSeen = 0
    private var settledAtMillis: Long? = null
    private var readyAtMillis: Long? = null
    private var readyEpochs = 0
    private var epochsFired2of4 = 0
    private var epochsFired6of8 = 0
    private var wakeWindowEpochs = 0
    private var firstWindowFire2of4Millis: Long? = null
    private var firstWindowFire6of8Millis: Long? = null
    private var windowFires2of4 = 0
    private var windowFires6of8 = 0

    fun reset() {
        settled = false
        settleWindow.clear()
        baselineHistory.clear()
        recentMovement.clear()
        epochsSeen = 0
        settledAtMillis = null
        readyAtMillis = null
        readyEpochs = 0
        epochsFired2of4 = 0
        epochsFired6of8 = 0
        wakeWindowEpochs = 0
        firstWindowFire2of4Millis = null
        firstWindowFire6of8Millis = null
        windowFires2of4 = 0
        windowFires6of8 = 0
    }

    fun onEpoch(
        timestampMillis: Long,
        vecRms: Float?,
        deltaThetaMaxDeg: Float?,
        alarmTimeMillis: Long? = null,
        wakeWindowMinutes: Int = 30
    ): CausalWakeDecision {
        epochsSeen++
        val validVec = vecRms?.takeIf { it.isFinite() }
        val inWindow = alarmTimeMillis != null && wakeWindowMinutes > 0 &&
            timestampMillis in (alarmTimeMillis - wakeWindowMinutes * 60_000L)..alarmTimeMillis

        if (!settled) {
            if (validVec == null) {
                settleWindow.clear()
                return CausalWakeDecision(
                    settled = false,
                    ready = false,
                    isMovement = true,
                    baselineP25 = null,
                    fired2of4 = false,
                    fired6of8 = false,
                    inWakeWindow = inWindow
                )
            }
            if (settleWindow.size == SETTLE_WINDOW_EPOCHS) settleWindow.removeFirst()
            settleWindow.addLast(validVec)
            if (settleWindow.size == SETTLE_WINDOW_EPOCHS) {
                val minVal = settleWindow.minOrNull() ?: 0f
                val maxVal = settleWindow.maxOrNull() ?: 0f
                if (maxVal / max(minVal, VEC_FLOOR) < SETTLE_MAX_MIN_RATIO) {
                    settled = true
                    if (settledAtMillis == null) settledAtMillis = timestampMillis
                }
            }
            if (!settled) {
                return CausalWakeDecision(
                    settled = false,
                    ready = false,
                    isMovement = false,
                    baselineP25 = null,
                    fired2of4 = false,
                    fired6of8 = false,
                    inWakeWindow = inWindow
                )
            }
        }

        val ready = baselineHistory.size >= MIN_BASELINE_EPOCHS
        val baselineP25 = if (ready) {
            percentileLinear(baselineHistory.sorted(), 0.25f)
        } else {
            null
        }
        val tilt = deltaThetaMaxDeg?.takeIf { it.isFinite() } ?: 0f
        val isMovement = validVec == null ||
            (ready && baselineP25 != null && validVec > MOVEMENT_MULTIPLIER * max(baselineP25, VEC_FLOOR)) ||
            tilt > TILT_DEG_THRESHOLD

        var fired2of4 = false
        var fired6of8 = false
        if (ready) {
            if (readyAtMillis == null) readyAtMillis = timestampMillis
            readyEpochs++
            if (recentMovement.size == 8) recentMovement.removeFirst()
            recentMovement.addLast(isMovement)
            fired2of4 = recentMovement.takeLast(4).count { it } >= 2
            fired6of8 = recentMovement.count { it } >= 6
            if (fired2of4) epochsFired2of4++
            if (fired6of8) epochsFired6of8++
            if (inWindow) {
                wakeWindowEpochs++
                if (fired2of4) {
                    windowFires2of4++
                    if (firstWindowFire2of4Millis == null) firstWindowFire2of4Millis = timestampMillis
                }
                if (fired6of8) {
                    windowFires6of8++
                    if (firstWindowFire6of8Millis == null) firstWindowFire6of8Millis = timestampMillis
                }
            }
        }

        // Past-only: append current valid sample AFTER evaluating this epoch.
        // Null/lift rows keep settled state and baseline intact without polluting it.
        if (validVec != null) {
            if (baselineHistory.size == TRAILING_BASELINE_EPOCHS) baselineHistory.removeFirst()
            baselineHistory.addLast(validVec)
        }

        return CausalWakeDecision(
            settled = true,
            ready = ready,
            isMovement = isMovement,
            baselineP25 = baselineP25,
            fired2of4 = fired2of4,
            fired6of8 = fired6of8,
            inWakeWindow = inWindow
        )
    }

    fun summary(): CausalWakeSummary = CausalWakeSummary(
        epochsSeen = epochsSeen,
        settledAtMillis = settledAtMillis,
        readyAtMillis = readyAtMillis,
        readyEpochs = readyEpochs,
        epochsFired2of4 = epochsFired2of4,
        epochsFired6of8 = epochsFired6of8,
        wakeWindowEpochs = wakeWindowEpochs,
        firstWindowFire2of4Millis = firstWindowFire2of4Millis,
        firstWindowFire6of8Millis = firstWindowFire6of8Millis,
        windowFires2of4 = windowFires2of4,
        windowFires6of8 = windowFires6of8
    )

    private fun percentileLinear(sorted: List<Float>, p: Float): Float {
        if (sorted.isEmpty()) return 0f
        if (sorted.size == 1) return sorted[0]
        val index = p.coerceIn(0f, 1f) * (sorted.size - 1)
        val lo = floor(index).toInt()
        val hi = ceil(index).toInt()
        if (lo == hi) return sorted[lo]
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (index - lo)
    }
}
