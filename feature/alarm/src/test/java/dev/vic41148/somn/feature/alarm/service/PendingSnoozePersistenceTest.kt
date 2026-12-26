package dev.vic41148.somn.feature.alarm.service

import android.app.AlarmManager
import android.content.Context
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingSnoozePersistenceTest {

    private lateinit var context: Context
    private lateinit var scheduler: AlarmSchedulerImpl
    private lateinit var shadowAm: ShadowAlarmManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        PendingSnoozeStore.clearAll(context)
        scheduler = AlarmSchedulerImpl(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        shadowAm = Shadows.shadowOf(alarmManager)
    }

    @After
    fun tearDown() {
        PendingSnoozeStore.clearAll(context)
    }

    @Test
    fun repeatingAlarmSnoozeSurvivesColdStartReschedule() {
        val now = System.currentTimeMillis()
        val tomorrowDow = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, 1)
        }.get(Calendar.DAY_OF_WEEK)
        val alarm = Alarm(id = 42L, hour = 7, minute = 0, isEnabled = true, repeatDays = setOf(tomorrowDow))
        val snoozeTime = now + 9 * 60_000L

        AlarmReceiver.scheduleSnooze(
            context = context,
            alarmId = alarm.id,
            timeInMillis = snoozeTime,
            label = alarm.label,
            vibration = alarm.vibrationEnabled,
            gradualSeconds = alarm.gradualVolumeSeconds,
            captchaType = alarm.captchaType.name,
            wakeWindowMinutes = alarm.wakeWindowMinutes
        )

        // Cold start re-arms all enabled alarms and pending snoozes
        scheduler.schedule(alarm)
        scheduler.rearmPendingSnoozes()

        val triggers = shadowAm.scheduledAlarms.map { it.triggerAtMs }
        assertTrue("Pending snooze must remain armed alongside regular alarm", snoozeTime in triggers)
        assertEquals(2, triggers.size)
    }

    @Test
    fun pendingSnoozeRearmsAfterRebootFromPersistentStore() {
        val now = System.currentTimeMillis()
        val snoozeTime = now + 5 * 60_000L

        AlarmReceiver.scheduleSnooze(
            context = context,
            alarmId = 7L,
            timeInMillis = snoozeTime,
            label = "One-shot",
            vibration = true,
            gradualSeconds = 60,
            captchaType = "NONE",
            wakeWindowMinutes = 30
        )
        // Simulate reboot clearing AlarmManager while device-protected storage persists
        while (shadowAm.nextScheduledAlarm != null) { /* drain */ }
        assertTrue(shadowAm.scheduledAlarms.isEmpty())

        scheduler.rearmPendingSnoozes()

        val triggers = shadowAm.scheduledAlarms.map { it.triggerAtMs }
        assertEquals(listOf(snoozeTime), triggers)
    }

    @Test
    fun cancelEditAndWipeCancelPendingSnoozes() {
        val now = System.currentTimeMillis()
        val snooze1 = now + 5 * 60_000L
        val snooze2 = now + 8 * 60_000L

        AlarmReceiver.scheduleSnooze(context, 1L, snooze1, "A", true, 60, "NONE", 30)
        AlarmReceiver.scheduleSnooze(context, 2L, snooze2, "B", true, 60, "NONE", 30)

        // Edit cancels snooze for alarm 1
        scheduler.cancelSnooze(1L)
        assertFalse(PendingSnoozeStore.getActive(context, now).any { it.alarmId == 1L })
        assertTrue(PendingSnoozeStore.getActive(context, now).any { it.alarmId == 2L })

        // Disable / delete cancels both regular and snooze
        scheduler.cancel(2L)
        assertTrue(PendingSnoozeStore.getActive(context, now).isEmpty())

        // Wipe / restore cancels all snoozes regardless of DB rows
        AlarmReceiver.scheduleSnooze(context, 99L, snooze1, "Orphan", true, 60, "NONE", 30)
        scheduler.cancelAllSnoozes()
        assertTrue(PendingSnoozeStore.getActive(context, now).isEmpty())
        assertTrue(shadowAm.scheduledAlarms.isEmpty())
    }
}
