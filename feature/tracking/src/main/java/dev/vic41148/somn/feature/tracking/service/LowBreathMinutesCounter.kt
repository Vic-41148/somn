package dev.vic41148.somn.feature.tracking.service

/**
 * Counts whole minutes in which the audio breathing estimate came in under
 * [LOW_BREATH_RATE_BPM] (D4). One count per clock minute with at least one low
 * estimate, so the Morning Review wording can honestly say "about N minutes"
 * without claiming a sustained minute of slow breathing. In-memory only, reset
 * at each session start.
 */
class LowBreathMinutesCounter {

    private val lock = Any()
    private val lowMinutes = mutableSetOf<Long>()

    fun record(brpm: Int?, timestampMillis: Long) {
        if (brpm == null || brpm >= LOW_BREATH_RATE_BPM) return
        synchronized(lock) {
            lowMinutes.add(timestampMillis / 60_000L)
        }
    }

    val minutes: Int
        get() = synchronized(lock) { lowMinutes.size }

    fun reset() {
        synchronized(lock) {
            lowMinutes.clear()
        }
    }

    companion object {
        const val LOW_BREATH_RATE_BPM = 8
    }
}

/** The just-ended session's low-breathing minute count, for Morning Review. */
data class LowBreathRateSummary(val sessionId: Long, val minutes: Int)
