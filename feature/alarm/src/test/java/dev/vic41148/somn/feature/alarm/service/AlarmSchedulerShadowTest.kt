package dev.vic41148.somn.feature.alarm.service

import android.app.AlarmManager
import android.content.Context
import dev.vic41148.somn.core.domain.model.Alarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowAlarmManager
import java.util.Calendar

/**
 * Exercises the real scheduling path (AlarmSchedulerImpl -> AlarmReceiver.scheduleAlarm ->
 * AlarmManager.setAlarmClock) against Robolectric's ShadowAlarmManager, verifying the
 * trigger instant actually handed to AlarmManager — not just the pure nextTriggerMillis
 * policy. Property assertions (weekday, bounds, first-occurrence) keep this independent
 * of the helper's own arithmetic.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmSchedulerShadowTest {

    private lateinit var context: Context
    private lateinit var scheduler: AlarmSchedulerImpl
    private lateinit var shadowAlarmManager: ShadowAlarmManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        scheduler = AlarmSchedulerImpl(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        shadowAlarmManager = Shadows.shadowOf(alarmManager)
    }

    private fun scheduledTriggerMillis(): Long {
        val scheduled = shadowAlarmManager.nextScheduledAlarm
        assertNotNull("AlarmManager has no scheduled alarm", scheduled)
        return scheduled!!.triggerAtMs
    }

    private fun calendarAt(millis: Long): Calendar =
        Calendar.getInstance().apply { timeInMillis = millis }

    @Test
    fun oneTimeAlarmSchedulesAtNextOccurrenceOfItsWallClockTime() {
        val now = System.currentTimeMillis()
        val target = Calendar.getInstance().apply { timeInMillis = now + 90_000L }
        val alarm = Alarm(
            id = 1L,
            hour = target.get(Calendar.HOUR_OF_DAY),
            minute = target.get(Calendar.MINUTE)
        )

        scheduler.schedule(alarm)

        val trigger = scheduledTriggerMillis()
        assertTrue("trigger $trigger must be after now $now", trigger > now)
        assertTrue(
            "one-time trigger should be within two minutes, was ${trigger - now}ms away",
            trigger - now < 120_000L
        )
        val triggerCal = calendarAt(trigger)
        assertEquals(alarm.hour, triggerCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(alarm.minute, triggerCal.get(Calendar.MINUTE))
    }

    @Test
    fun weekdayOnlyAlarmSchedulesOnNextMatchingWeekdayNotToday() {
        val now = System.currentTimeMillis()
        val tomorrowWeekday = calendarAt(now).apply {
            add(Calendar.DAY_OF_YEAR, 1)
        }.get(Calendar.DAY_OF_WEEK)
        val alarm = Alarm(
            id = 2L,
            hour = 6,
            minute = 0,
            repeatDays = setOf(tomorrowWeekday)
        )

        scheduler.schedule(alarm)

        val trigger = scheduledTriggerMillis()
        val triggerCal = calendarAt(trigger)
        assertEquals(
            "trigger must land on the alarm's repeat weekday",
            tomorrowWeekday,
            triggerCal.get(Calendar.DAY_OF_WEEK)
        )
        assertEquals(6, triggerCal.get(Calendar.HOUR_OF_DAY))
        assertTrue("trigger must be in the future", trigger > now)
        // First matching occurrence: one week earlier would already be in the past.
        assertTrue(
            "trigger must be the FIRST matching weekday",
            trigger - 7L * 24 * 60 * 60 * 1000 < now
        )
    }

    @Test
    fun todaysWeekdayAlarmAlreadyPassedSchedulesNextWeek() {
        val now = System.currentTimeMillis()
        val todayWeekday = calendarAt(now).get(Calendar.DAY_OF_WEEK)
        val alarm = Alarm(
            id = 3L,
            hour = 0,
            minute = 0,
            repeatDays = setOf(todayWeekday)
        )

        scheduler.schedule(alarm)

        val trigger = scheduledTriggerMillis()
        assertEquals(
            todayWeekday,
            calendarAt(trigger).get(Calendar.DAY_OF_WEEK)
        )
        assertTrue(
            "midnight today already passed; next occurrence is ~a week out, was ${trigger - now}ms",
            trigger - now > 5L * 24 * 60 * 60 * 1000
        )
    }
}
