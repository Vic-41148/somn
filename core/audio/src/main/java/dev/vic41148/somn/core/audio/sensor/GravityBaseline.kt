package dev.vic41148.somn.core.audio.sensor

import kotlin.math.abs
import kotlin.math.exp

/**
 * Per-device gravity-magnitude baseline for movement detection.
 *
 * Accelerometer magnitude (|a|) at rest is nominally 9.81 m/s², but individual sensors
 * read a constant offset from it (e.g. a steady 10.2 at rest on some Samsung devices).
 * Measuring movement as deviation from the fixed nominal value turns that offset into
 * permanent "movement": every epoch classified AWAKE, hypnograms painted solid orange,
 * and smart wake armed by a phone lying perfectly still.
 *
 * This tracks the device's own resting magnitude instead: a running average over the
 * first [INITIAL_WINDOW_MS] (the phone is typically put down right after starting a
 * session, and the norm stays near gravity even while handling it), then a slow
 * exponential track ([TAU_MS]) so sensor drift is absorbed while genuine movement —
 * whose norm oscillates far from baseline — still registers at full deviation.
 */
class GravityBaseline(initial: Float = NOMINAL_GRAVITY) {

    var value: Float = initial
        private set

    private var initialized = false
    private var firstTimestampNanos = 0L
    private var lastTimestampNanos = 0L
    private var initialSum = 0.0
    private var initialCount = 0

    /**
     * Returns the deviation of [magnitude] from the current baseline, then adapts the
     * baseline toward [magnitude]. The first sample seeds the baseline (deviation 0).
     */
    fun sample(magnitude: Float, timestampNanos: Long): Float {
        // Implausible magnitudes (sensor not reporting yet, e.g. emulator zeros/ramp at
        // startup) must not seed or drag the baseline: a bad seed makes real gravity look
        // like violent movement. Real accelerometers report ~9.81 from the first sample.
        if (!initialized && magnitude !in MIN_SEED_MAGNITUDE..MAX_SEED_MAGNITUDE) return 0f
        if (!initialized) {
            value = magnitude
            initialized = true
            firstTimestampNanos = timestampNanos
            lastTimestampNanos = timestampNanos
            initialSum = magnitude.toDouble()
            initialCount = 1
            return 0f
        }

        val deviation = abs(magnitude - value)
        // Only learn from plausible near-gravity samples: violent-movement magnitudes
        // still report their deviation above, but must not drag the baseline around.
        if (magnitude in MIN_PLAUSIBLE_MAGNITUDE..MAX_PLAUSIBLE_MAGNITUDE) {
            val elapsedMs = (timestampNanos - firstTimestampNanos) / 1_000_000L
            if (elapsedMs < INITIAL_WINDOW_MS) {
                initialSum += magnitude
                initialCount++
                value = (initialSum / initialCount).toFloat()
            } else {
                val dtMs = ((timestampNanos - lastTimestampNanos) / 1_000_000L)
                    .coerceIn(1L, MAX_DT_MS)
                val alpha = (1.0 - exp(-dtMs.toDouble() / TAU_MS)).toFloat()
                value += alpha * (magnitude - value)
            }
            lastTimestampNanos = timestampNanos
        }
        return deviation
    }

    fun reset() {
        value = NOMINAL_GRAVITY
        initialized = false
        firstTimestampNanos = 0L
        lastTimestampNanos = 0L
        initialSum = 0.0
        initialCount = 0
    }

    companion object {
        const val NOMINAL_GRAVITY = 9.81f

        /** Fast-estimation window after the first sample (running average). */
        const val INITIAL_WINDOW_MS = 5_000L

        /** Slow tracking time constant after the initial window. */
        const val TAU_MS = 120_000.0

        /** Cap on a single EMA step so delivery gaps cannot jump the baseline. */
        const val MAX_DT_MS = 1_000L

        /** Below/above this a magnitude reading is a not-ready sensor, not gravity. */
        const val MIN_PLAUSIBLE_MAGNITUDE = 5.0f
        const val MAX_PLAUSIBLE_MAGNITUDE = 15.0f

        /** Seeding requires a near-gravity settled reading, not a startup ramp value. */
        const val MIN_SEED_MAGNITUDE = 7.0f
        const val MAX_SEED_MAGNITUDE = 13.0f
    }
}
