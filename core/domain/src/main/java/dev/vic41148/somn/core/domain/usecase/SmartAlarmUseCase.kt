package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepStage

/**
 * Smart Alarm logic. Determines if an alarm should trigger early
 * based on the user's current sleep stage, to avoid waking
 * them from deep sleep (to minimize sleep inertia).
 */
class SmartAlarmUseCase {

    /**
     * @param currentTimeMillis Current epoch time in ms.
     * @param alarmTimeMillis Scheduled alarm time in ms.
     * @param wakeWindowMinutes The window (in minutes) before the alarm where early waking is allowed.
     * @param currentStage The latest classified sleep stage.
     * @param movementMagnitude Baseline-relative movement magnitude (m/s^2) of the triggering epoch/spike.
     * @param minMovementMagnitude User-configured sensitivity floor (0.00..0.20 m/s^2); 0 allows any light/awake.
     * @return True if the alarm should ring now, False otherwise.
     */
    fun shouldWakeEarly(
        currentTimeMillis: Long,
        alarmTimeMillis: Long,
        wakeWindowMinutes: Int,
        currentStage: SleepStage,
        movementMagnitude: Float = Float.MAX_VALUE,
        minMovementMagnitude: Float = 0f
    ): Boolean {
        // If the exact alarm time is reached or passed, wake up immediately
        if (currentTimeMillis >= alarmTimeMillis) {
            return true
        }

        val windowStartMillis = alarmTimeMillis - (wakeWindowMinutes * 60 * 1000L)

        // If we are outside the wake window, do not wake
        if (currentTimeMillis < windowStartMillis) {
            return false
        }

        // Inside the wake window: only wake if in LIGHT sleep or AWAKE and movement clears the sensitivity floor
        if (currentStage != SleepStage.LIGHT && currentStage != SleepStage.AWAKE) {
            return false
        }
        return minMovementMagnitude <= 0f || movementMagnitude >= minMovementMagnitude
    }

    companion object {
        const val PRESET_ANY = 0.00f
        const val PRESET_MINOR = 0.02f
        const val PRESET_TURN = 0.05f
        const val PRESET_STRONG = 0.10f
        const val PRESET_SUSTAINED = 0.15f
        const val MAX_MIN_MAGNITUDE = 0.20f
    }
}
