package dev.vic41148.somn.core.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class AlarmNextTriggerTest {

    /** Builds epoch millis for a local wall-clock date/time (month is 1-based here). */
    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun fields(millis: Long): Triple<Int, Int, Int> =
        Calendar.getInstance().apply { timeInMillis = millis }.let {
            Triple(
                it.get(Calendar.MONTH) + 1,
                it.get(Calendar.DAY_OF_MONTH),
                it.get(Calendar.HOUR_OF_DAY)
            )
        }

    // 2026-12-07 is a Monday, 2026-12-09 a Wednesday, 2026-12-12 a Saturday.

    @Test
    fun `one-time alarm later today fires today`() {
        val alarm = Alarm(hour = 23, minute = 30)
        val result = alarm.nextTriggerMillis(millis(2026, 12, 7, 22, 0))
        assertEquals(Triple(12, 7, 23), fields(result))
    }

    @Test
    fun `one-time alarm already passed fires tomorrow`() {
        val alarm = Alarm(hour = 6, minute = 0)
        val result = alarm.nextTriggerMillis(millis(2026, 12, 7, 22, 0))
        assertEquals(Triple(12, 8, 6), fields(result))
    }

    @Test
    fun `weekday alarm on Friday evening fires Monday`() {
        val weekdays = setOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
            Calendar.THURSDAY, Calendar.FRIDAY
        )
        val alarm = Alarm(hour = 6, minute = 0, repeatDays = weekdays)
        // Friday 2026-12-11 22:00 -> Monday 2026-12-14 06:00, not Saturday.
        val result = alarm.nextTriggerMillis(millis(2026, 12, 11, 22, 0))
        assertEquals(Triple(12, 14, 6), fields(result))
    }

    @Test
    fun `weekday alarm on matching day before its time fires today`() {
        val alarm = Alarm(hour = 7, minute = 0, repeatDays = setOf(Calendar.WEDNESDAY))
        val result = alarm.nextTriggerMillis(millis(2026, 12, 9, 5, 0))
        assertEquals(Triple(12, 9, 7), fields(result))
    }

    @Test
    fun `single-weekday alarm after its time fires next week`() {
        val alarm = Alarm(hour = 6, minute = 0, repeatDays = setOf(Calendar.WEDNESDAY))
        val result = alarm.nextTriggerMillis(millis(2026, 12, 9, 22, 0))
        assertEquals(Triple(12, 16, 6), fields(result))
    }

    @Test
    fun `repeating alarm at exact trigger millisecond advances to next occurrence`() {
        val alarm = Alarm(hour = 7, minute = 0, repeatDays = setOf(Calendar.MONDAY))
        val exact = millis(2026, 12, 7, 7, 0)
        val result = alarm.nextTriggerMillis(exact)
        assertEquals(Triple(12, 14, 7), fields(result))
    }

    @Test
    fun `smart wake early fire on repeating alarm skips same-day set time`() {
        val alarm = Alarm(hour = 7, minute = 0, repeatDays = setOf(Calendar.MONDAY))
        val mon0640 = millis(2026, 12, 7, 6, 40)
        val mon0700 = millis(2026, 12, 7, 7, 0)
        val result = alarm.nextTriggerAfterFire(
            firedAtMillis = mon0640,
            scheduledTriggerMillis = mon0700
        )
        assertEquals(Triple(12, 14, 7), fields(result))
    }

    @Test
    fun `smart wake early fire on weekday alarm advances to next weekday`() {
        val alarm = Alarm(
            hour = 7,
            minute = 0,
            repeatDays = setOf(Calendar.MONDAY, Calendar.TUESDAY)
        )
        val mon0640 = millis(2026, 12, 7, 6, 40)
        val mon0700 = millis(2026, 12, 7, 7, 0)
        val result = alarm.nextTriggerAfterFire(
            firedAtMillis = mon0640,
            scheduledTriggerMillis = mon0700
        )
        assertEquals(Triple(12, 8, 7), fields(result))
    }
}
