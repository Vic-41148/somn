package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.ZoneId

enum class EditSessionTimeError {
    END_NOT_AFTER_START,
    TOO_SHORT,
    TOO_LONG,
    IN_FUTURE
}

data class EditedSessionResult(
    val session: SleepSession,
    val keptEpochs: List<SleepEpoch>,
    val droppedEpochCount: Int
)

private const val MIN_EDIT_WINDOW_MS = 60_000L
private const val MAX_EDIT_WINDOW_MS = 36L * 3_600_000L

/**
 * Use case for creating and editing sleep sessions manually.
 *
 * Research doc competitor gap: "Cannot manually edit a session retroactively"
 *, cited as a key failure for Sleep Cycle, and nobody does it well.
 */
class ManualSessionUseCase {

    /**
     * Validate and prepare a retroactive sleep session from manually entered times.
     *
     * @param startTimeMillis User-entered bed time
     * @param endTimeMillis User-entered wake time
     * @param timezoneId IANA timezone for the session (defaults to device timezone, F-13)
     * @return A SleepSession ready to be persisted, or null if invalid
     */
    fun createManualSession(
        startTimeMillis: Long,
        endTimeMillis: Long,
        timezoneId: String = ZoneId.systemDefault().id,
        sessionType: SessionType = SessionType.MAIN_SLEEP
    ): SleepSession? {
        if (endTimeMillis <= startTimeMillis) return null

        val durationMinutes = ((endTimeMillis - startTimeMillis) / 60_000).toInt()
        if (durationMinutes < 15) return null // Minimum 15 min for a valid session

        val safeZone = runCatching { ZoneId.of(timezoneId).id }
            .getOrDefault(ZoneId.systemDefault().id)

        return SleepSession(
            startTimeMillis = startTimeMillis,
            endTimeMillis = endTimeMillis,
            sleepDurationMinutes = durationMinutes,
            timeInBedMinutes = durationMinutes,
            sleepEfficiency = 90f, // Assumed for manual entry (no sensor data)
            isCompleted = true,
            sessionType = sessionType,
            timezoneId = safeZone
        )
    }

    /**
     * Adjust session times and recalculate metrics.
     * Used when user corrects bed time or wake time after tracking.
     *
     * @param session Original session
     * @param newStartMillis Adjusted bed time (or null to keep existing)
     * @param newEndMillis Adjusted wake time (or null to keep existing)
     * @return Updated session with recalculated duration and time-in-bed
     */
    fun adjustSessionTimes(
        session: SleepSession,
        newStartMillis: Long? = null,
        newEndMillis: Long? = null
    ): SleepSession {
        val start = newStartMillis ?: session.startTimeMillis
        val end = newEndMillis ?: session.endTimeMillis

        if (end <= start) return session // Invalid adjustment, return original

        // A no-op save must preserve the stored metrics exactly. Recomputing from
        // the window can drift by a minute on truncated millis (and shrinks diary
        // nights, whose stored start is already onset-shifted, see below).
        if (start == session.startTimeMillis && end == session.endTimeMillis) return session

        if (session.sessionType == SessionType.DIARY) {
            // DiarySessionUseCase stores startTimeMillis = bedtime + latency and
            // timeInBedMinutes over the full tapped block, so the edit window the
            // UI passes in (prefilled from the stored start) is onset-based.
            // Rebuild time in bed from it without subtracting latency a second
            // time: sleep = new window - the WASO implied by the stored row.
            val latency = session.sleepOnsetMinutes.coerceAtLeast(0)
            val impliedWaso = (session.timeInBedMinutes - latency - session.sleepDurationMinutes)
                .coerceAtLeast(0)
            val windowMinutes = ((end - start) / 60_000).toInt()
            val newTimeInBed = windowMinutes + latency
            val newSleepDuration = (windowMinutes - impliedWaso).coerceAtLeast(0)
            val newEfficiency = if (newTimeInBed > 0) {
                (newSleepDuration.toFloat() / newTimeInBed * 100)
            } else {
                0f
            }
            return session.copy(
                startTimeMillis = start,
                endTimeMillis = end,
                timeInBedMinutes = newTimeInBed,
                sleepDurationMinutes = newSleepDuration,
                sleepEfficiency = newEfficiency
            )
        }

        val newTimeInBed = ((end - start) / 60_000).toInt()
        // Preserve the ratio of sleep to time-in-bed
        val ratio = if (session.timeInBedMinutes > 0)
            session.sleepDurationMinutes.toFloat() / session.timeInBedMinutes
        else 0.9f
        val newSleepDuration = (newTimeInBed * ratio).toInt()
        val newEfficiency = if (newTimeInBed > 0) (newSleepDuration.toFloat() / newTimeInBed * 100) else 0f

        return session.copy(
            startTimeMillis = start,
            endTimeMillis = end,
            timeInBedMinutes = newTimeInBed,
            sleepDurationMinutes = newSleepDuration,
            sleepEfficiency = newEfficiency
        )
    }

    /**
     * Extend a session (e.g., user fell back asleep after initial wake detection).
     *
     * @param session Original session
     * @param additionalMinutes Minutes to add to end time
     * @return Extended session
     */
    fun extendSession(session: SleepSession, additionalMinutes: Int): SleepSession {
        val newEnd = session.endTimeMillis + (additionalMinutes * 60_000L)
        return adjustSessionTimes(session, newEndMillis = newEnd)
    }

    /** Validates a proposed session edit window against #144 bounds (1m..36h, no future times). */
    fun validateEditWindow(
        startTimeMillis: Long,
        endTimeMillis: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): EditSessionTimeError? = when {
        endTimeMillis <= startTimeMillis -> EditSessionTimeError.END_NOT_AFTER_START
        endTimeMillis > nowMillis -> EditSessionTimeError.IN_FUTURE
        (endTimeMillis - startTimeMillis) < MIN_EDIT_WINDOW_MS -> EditSessionTimeError.TOO_SHORT
        (endTimeMillis - startTimeMillis) > MAX_EDIT_WINDOW_MS -> EditSessionTimeError.TOO_LONG
        else -> null
    }

    /**
     * Applies user-corrected start/end times to an existing completed session (#144).
     *
     * Sessions with recorded epochs drop epochs outside `[newStartMillis, newEndMillis)` and
     * recompute all metrics (duration, time in bed, efficiency, stage %, onset, wake events).
     * Epochless sessions (manual add / CSV import) preserve stage percentages and scale duration.
     */
    fun editSessionTimes(
        session: SleepSession,
        epochs: List<SleepEpoch>,
        newStartMillis: Long,
        newEndMillis: Long,
        editedAtMillis: Long = System.currentTimeMillis(),
        targetSleepMinutes: Int = 480,
        oversleepThresholdMinutes: Int = 120
    ): EditedSessionResult? {
        if (validateEditWindow(newStartMillis, newEndMillis, editedAtMillis) != null) return null

        return if (epochs.isNotEmpty()) {
            val kept = epochs
                .filter { it.timestampMillis in newStartMillis until newEndMillis }
                .sortedBy { it.timestampMillis }
            val updated = summarizeEpochsIntoSession(
                session = session,
                epochs = kept,
                startTimeMillis = newStartMillis,
                endTimeMillis = newEndMillis,
                targetSleepMinutes = targetSleepMinutes,
                oversleepThresholdMinutes = oversleepThresholdMinutes
            ).copy(editedAtMillis = editedAtMillis)
            EditedSessionResult(
                session = updated,
                keptEpochs = kept,
                droppedEpochCount = epochs.size - kept.size
            )
        } else {
            val scaled = adjustSessionTimes(session, newStartMillis = newStartMillis, newEndMillis = newEndMillis)
            val updated = scaled.copy(
                isOversleep = (scaled.sessionType == SessionType.MAIN_SLEEP ||
                    scaled.sessionType == SessionType.SHIFT ||
                    scaled.sessionType == SessionType.DIARY) &&
                    scaled.sleepDurationMinutes > (targetSleepMinutes + oversleepThresholdMinutes),
                editedAtMillis = editedAtMillis
            )
            EditedSessionResult(
                session = updated,
                keptEpochs = emptyList(),
                droppedEpochCount = 0
            )
        }
    }
}
