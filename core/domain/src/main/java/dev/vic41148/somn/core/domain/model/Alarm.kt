package dev.vic41148.somn.core.domain.model

/**
 * Domain model for an alarm configuration.
 */
data class Alarm(
    val id: Long = 0,
    val hour: Int,                      // 0-23
    val minute: Int,                    // 0-59
    val label: String = "",
    val isEnabled: Boolean = true,
    val repeatDays: Set<Int> = emptySet(),  // Calendar.MONDAY, etc.
    val wakeWindowMinutes: Int = 30,
    val snoozeDurationMinutes: Int = 9,
    val maxSnoozeCount: Int = 3,
    val soundUri: String = "",
    val vibrationEnabled: Boolean = true,
    val gradualVolumeSeconds: Int = 60,
    val captchaType: CaptchaType = CaptchaType.NONE
) {
    val timeFormatted: String
        get() {
            val h = if (hour % 12 == 0) 12 else hour % 12
            val amPm = if (hour < 12) "AM" else "PM"
            return String.format("%d:%02d %s", h, minute, amPm)
        }

    /**
     * Epoch millis of the next firing strictly after [nowMillis], honoring [repeatDays]
     * (Calendar.DAY_OF_WEEK values; empty = one-time, today or tomorrow). This is the
     * single source of truth shared by the scheduler, smart-wake watching, the Home
     * smart-alarm card, and the alarm widget - each used to re-derive "next" from
     * time-of-day only, which watched the wrong day for weekday-only alarms.
     */
    fun nextTriggerMillis(nowMillis: Long = System.currentTimeMillis()): Long {
        val calendar = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (repeatDays.isEmpty()) {
            if (calendar.timeInMillis <= nowMillis) {
                calendar.add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            return calendar.timeInMillis
        }
        for (daysToAdd in 0..7) {
            val candidate = calendar.clone() as java.util.Calendar
            candidate.add(java.util.Calendar.DAY_OF_YEAR, daysToAdd)
            if (candidate.timeInMillis > nowMillis &&
                candidate.get(java.util.Calendar.DAY_OF_WEEK) in repeatDays
            ) {
                return candidate.timeInMillis
            }
        }
        // repeatDays held no valid day-of-week; fall back to the next one-time occurrence
        // rather than looping forever.
        if (calendar.timeInMillis <= nowMillis) {
            calendar.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        return calendar.timeInMillis
    }

    /**
     * Computes the next repeating occurrence after an alarm has already fired.
     * When smart wake fires early (e.g., 06:40 for a 07:00 alarm) or AlarmManager delivers
     * slightly early, advancing past [scheduledTriggerMillis] ensures the same day's
     * occurrence is never re-armed to ring a second time (F-05).
     */
    fun nextTriggerAfterFire(
        firedAtMillis: Long = System.currentTimeMillis(),
        scheduledTriggerMillis: Long = -1L
    ): Long {
        val referenceMillis = maxOf(firedAtMillis, scheduledTriggerMillis) + 60_000L
        return nextTriggerMillis(referenceMillis)
    }
}

enum class CaptchaType(val displayName: String) {
    NONE("None"),
    MATH("Math Problem"),
    SHAKE("Shake Phone"),
    QR_SCAN("QR Code Scan"),
    NFC("NFC Tag Tap")
}
