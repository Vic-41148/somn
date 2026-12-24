package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage

/** One clamped export window: a stage slice Health Connect accepts as-is. */
data class ExportWindow(
    val startMillis: Long,
    val endMillis: Long,
    val stage: SleepStage,
)

/** Result of export sanitizing: windows to write, or the reason nothing writes. */
sealed interface ExportableSleepStages {
    data class Ready(val stages: List<ExportWindow>) : ExportableSleepStages
    data class Skipped(val reason: String) : ExportableSleepStages
}

private const val EPOCH_MILLIS = 30_000L
private const val MIN_EXPORT_MILLIS = 10 * 60_000L
private const val MAX_EXPORT_MILLIS = 24 * 60 * 60_000L

/**
 * Clamps raw 30-second epochs into non-overlapping windows Health Connect
 * accepts. Stored epochs stay untouched; this runs only at export time.
 *
 * A lift or big movement can insert an awake epoch mid-window (overlapping
 * the next epoch) or just before Wake Up (ending after the session). Health
 * Connect rejects the whole record for either shape, so overlapping input
 * loses the entire night. Clamping each window to the next epoch start and
 * to the session bounds keeps the night exportable.
 *
 * Sessions under 10 minutes (accidental starts) and over 24 hours (forgotten
 * Wake Up) never export.
 */
fun exportableSleepStages(session: SleepSession, epochs: List<SleepEpoch>): ExportableSleepStages {
    val start = session.startTimeMillis
    val end = session.endTimeMillis
    if (end <= start) return ExportableSleepStages.Skipped("session end is not after start")
    val durationMillis = end - start
    if (durationMillis > MAX_EXPORT_MILLIS) {
        return ExportableSleepStages.Skipped("session longer than 24 hours")
    }
    if (durationMillis < MIN_EXPORT_MILLIS) {
        return ExportableSleepStages.Skipped("session shorter than 10 minutes")
    }

    val sorted = epochs.sortedBy { it.timestampMillis }
    val stages = sorted.mapIndexed { index, epoch ->
        val nextStart = sorted.getOrNull(index + 1)?.timestampMillis ?: Long.MAX_VALUE
        ExportWindow(
            startMillis = maxOf(epoch.timestampMillis, start),
            endMillis = minOf(epoch.timestampMillis + EPOCH_MILLIS, nextStart, end),
            stage = epoch.stage,
        )
    }.filter { it.endMillis > it.startMillis }

    if (stages.isEmpty()) return ExportableSleepStages.Skipped("no valid stages remain")
    return ExportableSleepStages.Ready(stages)
}
