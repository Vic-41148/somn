package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

data class TimestampedVitalSample(
    val timestampMillis: Long,
    val heartRateBpm: Float? = null,
    val hrvRmssdMs: Float? = null
)

enum class WearableFusionStatus {
    INSUFFICIENT_DATA,
    AGREES,
    LOW_CONFIDENCE_DISAGREEMENT
}

data class WearableFusionAssessment(
    val status: WearableFusionStatus,
    val usableVitalsEpochs: Int,
    val disagreedDeepEpochs: Int,
    val totalDeepEpochsWithVitals: Int,
    val message: String
)

/**
 * Retrospective wearable HR/HRV confidence fusion (4.7 / F09 / D6).
 *
 * v1 never rewrites movement-derived sleep stages; it only aligns imported
 * Health Connect HR/HRV timestamps with persisted epochs and reports whether
 * wearable physiology agrees with movement, disagrees, or has insufficient data.
 */
object WearableVitalsFusionUseCase {

    const val MIN_USABLE_VITALS_EPOCHS = 30
    const val EPOCH_ALIGNMENT_TOLERANCE_MS = 60_000L
    const val HR_ELEVATION_AWAKE_BPM = 12.0f
    const val HRV_DROP_RATIO = 0.65f
    const val DISAGREEMENT_FRACTION_THRESHOLD = 0.35f
    const val MIN_DISAGREED_DEEP_EPOCHS = 6

    const val MSG_INSUFFICIENT = "Insufficient wearable data"
    const val MSG_DISAGREEMENT = "Low confidence — wearable HR/HRV disagrees with movement"
    const val MSG_AGREES = "Wearable HR/HRV agrees with movement"

    fun assess(
        epochs: List<SleepEpoch>,
        samples: List<TimestampedVitalSample>,
        restingHeartRateBpm: Float? = null
    ): WearableFusionAssessment {
        if (epochs.isEmpty() || samples.isEmpty()) {
            return WearableFusionAssessment(
                status = WearableFusionStatus.INSUFFICIENT_DATA,
                usableVitalsEpochs = 0,
                disagreedDeepEpochs = 0,
                totalDeepEpochsWithVitals = 0,
                message = MSG_INSUFFICIENT
            )
        }

        val aligned = epochs.map { epoch ->
            val window = samples.filter {
                abs(it.timestampMillis - epoch.timestampMillis) <= EPOCH_ALIGNMENT_TOLERANCE_MS
            }
            val hrs = window.mapNotNull { it.heartRateBpm }
            val hrvs = window.mapNotNull { it.hrvRmssdMs }
            val avgHr = hrs.takeIf { it.isNotEmpty() }?.average()?.toFloat()
            val avgHrv = hrvs.takeIf { it.isNotEmpty() }?.average()?.toFloat()
            Triple(epoch, avgHr, avgHrv)
        }.filter { it.second != null || it.third != null }

        if (aligned.size < MIN_USABLE_VITALS_EPOCHS) {
            return WearableFusionAssessment(
                status = WearableFusionStatus.INSUFFICIENT_DATA,
                usableVitalsEpochs = aligned.size,
                disagreedDeepEpochs = 0,
                totalDeepEpochsWithVitals = 0,
                message = MSG_INSUFFICIENT
            )
        }

        val allHrs = aligned.mapNotNull { it.second }.sorted()
        val allHrvs = aligned.mapNotNull { it.third }.sorted()
        val baselineHr = restingHeartRateBpm ?: percentile(allHrs, 0.10f)
        val medianHrv = percentile(allHrvs, 0.50f)

        var totalDeepWithVitals = 0
        var disagreedDeep = 0
        for ((epoch, hr, hrv) in aligned) {
            if (epoch.stage != SleepStage.DEEP) continue
            totalDeepWithVitals++
            val elevatedHr = hr != null && baselineHr != null && hr >= baselineHr + HR_ELEVATION_AWAKE_BPM
            val suppressedHrv = hrv != null && medianHrv != null && hrv <= medianHrv * HRV_DROP_RATIO
            if (elevatedHr || suppressedHrv) {
                disagreedDeep++
            }
        }

        val disagrees = totalDeepWithVitals > 0 &&
            disagreedDeep >= MIN_DISAGREED_DEEP_EPOCHS &&
            disagreedDeep.toFloat() / totalDeepWithVitals.toFloat() >= DISAGREEMENT_FRACTION_THRESHOLD

        return if (disagrees) {
            WearableFusionAssessment(
                status = WearableFusionStatus.LOW_CONFIDENCE_DISAGREEMENT,
                usableVitalsEpochs = aligned.size,
                disagreedDeepEpochs = disagreedDeep,
                totalDeepEpochsWithVitals = totalDeepWithVitals,
                message = MSG_DISAGREEMENT
            )
        } else {
            WearableFusionAssessment(
                status = WearableFusionStatus.AGREES,
                usableVitalsEpochs = aligned.size,
                disagreedDeepEpochs = disagreedDeep,
                totalDeepEpochsWithVitals = totalDeepWithVitals,
                message = MSG_AGREES
            )
        }
    }

    private fun percentile(sorted: List<Float>, p: Float): Float? {
        if (sorted.isEmpty()) return null
        if (sorted.size == 1) return sorted[0]
        val idx = p.coerceIn(0f, 1f) * (sorted.size - 1)
        val lo = floor(idx).toInt()
        val hi = ceil(idx).toInt()
        if (lo == hi) return sorted[lo]
        val frac = idx - lo
        return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
    }
}
