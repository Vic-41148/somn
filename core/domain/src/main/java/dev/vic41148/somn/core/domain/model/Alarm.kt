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
    fun nextTriggerMillis(
        nowMillis: Long = System.currentTimeMillis(),
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
    ): Long {
        // Built directly in [zone] via java.time, one candidate per calendar
        // date. The previous Calendar field-set + add(DAY_OF_YEAR) path fired
        // a 02:30 alarm an hour early (01:30) when the next occurrence fell
        // in the spring-forward gap. ZonedDateTime.of resolves a gap time
        // forward out of the gap (02:30 -> 03:30) and an overlap time to its
        // earlier occurrence, which nextTriggerAfterFire then steps past.
        val localTime = java.time.LocalTime.of(hour, minute)
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        fun triggerOn(date: java.time.LocalDate): Long =
            java.time.ZonedDateTime.of(date, localTime, zone).toInstant().toEpochMilli()
        fun nextOneTime(): Long {
            val todayTrigger = triggerOn(today)
            return if (todayTrigger > nowMillis) todayTrigger else triggerOn(today.plusDays(1))
        }
        if (repeatDays.isEmpty()) return nextOneTime()
        val repeatDayOfWeek = repeatDays.mapNotNull { calendarDayToDayOfWeek(it) }.toSet()
        for (daysToAdd in 0..7) {
            val date = today.plusDays(daysToAdd.toLong())
            if (date.dayOfWeek in repeatDayOfWeek) {
                val candidate = triggerOn(date)
                if (candidate > nowMillis) return candidate
            }
        }
        // repeatDays held no valid day-of-week; fall back to the next one-time
        // occurrence rather than looping forever.
        return nextOneTime()
    }

    private fun calendarDayToDayOfWeek(day: Int): java.time.DayOfWeek? = when (day) {
        java.util.Calendar.SUNDAY -> java.time.DayOfWeek.SUNDAY
        java.util.Calendar.MONDAY -> java.time.DayOfWeek.MONDAY
        java.util.Calendar.TUESDAY -> java.time.DayOfWeek.TUESDAY
        java.util.Calendar.WEDNESDAY -> java.time.DayOfWeek.WEDNESDAY
        java.util.Calendar.THURSDAY -> java.time.DayOfWeek.THURSDAY
        java.util.Calendar.FRIDAY -> java.time.DayOfWeek.FRIDAY
        java.util.Calendar.SATURDAY -> java.time.DayOfWeek.SATURDAY
        else -> null
    }

    /**
     * Computes the next repeating occurrence after an alarm has already fired.
     * When smart wake fires early (e.g., 06:40 for a 07:00 alarm) or AlarmManager delivers
     * slightly early, advancing past [scheduledTriggerMillis] ensures the same day's
     * occurrence is never re-armed to ring a second time (F-05).
     */
    fun nextTriggerAfterFire(
        firedAtMillis: Long = System.currentTimeMillis(),
        scheduledTriggerMillis: Long = -1L,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
    ): Long {
        val referenceMillis = maxOf(firedAtMillis, scheduledTriggerMillis) + 60_000L
        return nextTriggerMillis(referenceMillis, zone)
    }
}

enum class CaptchaType(val displayName: String) {
    NONE("None"),
    MATH("Math Problem"),
    SHAKE("Shake Phone"),
    QR_SCAN("QR Code Scan"),
    NFC("NFC Tag Tap")
}
