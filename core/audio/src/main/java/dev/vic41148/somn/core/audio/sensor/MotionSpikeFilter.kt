package dev.vic41148.somn.core.audio.sensor

/**
 * 3.2 (#204): decides whether a closed audio event was probably mattress/phone
 * noise rather than a sound from the sleeper.
 *
 * Two different phone-side noises land in the microphone. A gross bump or pickup
 * arrives as one large accelerometer excursion (SIGNIFICANT_MOTION/PHONE_LIFTED),
 * and a DND notification buzz arrives as sustained small-amplitude jitter from
 * the vibration motor (see [VibrationBurstDetector]). Both used to be saved as
 * false "snoring"/"talking" clips because the audio and motion streams never
 * met. The tracking service keeps a short ring buffer of spike timestamps from
 * both sources and drops an event whose active window overlaps a spike.
 */

/** Default slack around an audio event's window when matching motion spikes. */
const val MOTION_SPIKE_PADDING_MS = 1_000L

/**
 * True when any spike timestamp falls inside [eventStartMs]-[paddingMs] ..
 * [eventEndMs]+[paddingMs] (inclusive). Padding absorbs classifier hangover
 * (an event closes seconds after it started) and sensor/audio clock skew.
 */
fun overlapsMotionSpike(
    eventStartMs: Long,
    eventEndMs: Long,
    spikeTimestampsMs: Collection<Long>,
    paddingMs: Long = MOTION_SPIKE_PADDING_MS
): Boolean {
    val windowStart = eventStartMs - paddingMs
    val windowEnd = eventEndMs + paddingMs
    return spikeTimestampsMs.any { it in windowStart..windowEnd }
}

/**
 * Detects vibration-motor bursts in the magnitude-deviation stream.
 *
 * A buzz is sustained small jitter: consecutive samples clearly above resting
 * noise but below the gross-motion threshold, lasting at least
 * [MIN_BURST_SPAN_MS] over at least [MIN_JITTER_SAMPLES] samples. A single
 * sample above [GROSS_THRESHOLD] is a bump, not a buzz, and breaks any run.
 * Once confirmed, a burst re-emits at most once per [REEMIT_COOLDOWN_MS] while
 * the jitter continues, so a seconds-long buzz stays covered by spike padding
 * without minting a spike per sample.
 *
 * Pure and timestamp-driven (no assumed sample rate), so host-JVM tests can
 * replay synthetic streams. Returns the burst-start timestamp on confirm.
 */
class VibrationBurstDetector {

    private var runStartMs: Long? = null
    private var runLastMs: Long = Long.MIN_VALUE
    private var runSamples: Int = 0
    private var lastEmitMs: Long? = null

    fun onSample(deviation: Float, timestampMillis: Long): Long? {
        if (deviation <= JITTER_MIN || deviation >= GROSS_THRESHOLD) {
            resetRun()
            return null
        }
        val start = runStartMs
        if (start == null || timestampMillis < runLastMs ||
            timestampMillis - runLastMs > MAX_SAMPLE_GAP_MS
        ) {
            runStartMs = timestampMillis
            runSamples = 1
        } else {
            runSamples++
        }
        runLastMs = timestampMillis

        val confirmed = runSamples >= MIN_JITTER_SAMPLES &&
            timestampMillis - runStartMs!! >= MIN_BURST_SPAN_MS
        if (!confirmed) return null
        val lastEmit = lastEmitMs
        if (lastEmit != null && timestampMillis - lastEmit < REEMIT_COOLDOWN_MS) {
            return null
        }
        lastEmitMs = timestampMillis
        return if (lastEmit == null) runStartMs!! else timestampMillis
    }

    fun reset() {
        resetRun()
        lastEmitMs = null
    }

    private fun resetRun() {
        runStartMs = null
        runSamples = 0
        runLastMs = Long.MIN_VALUE
    }

    companion object {
        /** Above resting-sensor noise, below anything a rolling-over sleeper causes. */
        const val JITTER_MIN = 0.12f

        /** At/above this a sample is a gross bump (handled as significant motion). */
        const val GROSS_THRESHOLD = 1.5f

        const val MIN_JITTER_SAMPLES = 4
        const val MIN_BURST_SPAN_MS = 300L

        /** Samples arrive near 10Hz; a wider gap means the run is not sustained. */
        const val MAX_SAMPLE_GAP_MS = 250L

        const val REEMIT_COOLDOWN_MS = 1_000L
    }
}
