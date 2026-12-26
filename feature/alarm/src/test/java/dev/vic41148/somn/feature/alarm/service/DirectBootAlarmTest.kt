package dev.vic41148.somn.feature.alarm.service

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.UserManager
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.CaptchaType
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import dev.vic41148.somn.feature.alarm.receiver.AlarmReschedulePolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DirectBootAlarmTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        DirectBootAlarmStore.clearAll(context)
        PendingSnoozeStore.clearAll(context)
        val um = context.getSystemService(UserManager::class.java)
        Shadows.shadowOf(um).setUserUnlocked(true)
    }

    @After
    fun tearDown() {
        val um = context.getSystemService(UserManager::class.java)
        Shadows.shadowOf(um).setUserUnlocked(true)
        DirectBootAlarmStore.clearAll(context)
        PendingSnoozeStore.clearAll(context)
    }

    @Test
    fun lockedBootRearmsMirroredAlarmsAndSnoozesWithoutTouchingCeStorage() {
        val scheduler = AlarmSchedulerImpl(context)
        val tomorrowDow = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
        }.get(Calendar.DAY_OF_WEEK)
        val alarm = Alarm(
            id = 11L,
            hour = 6,
            minute = 30,
            label = "Work",
            isEnabled = true,
            repeatDays = setOf(tomorrowDow),
            captchaType = CaptchaType.MATH
        )
        scheduler.schedule(alarm)
        val snoozeAt = System.currentTimeMillis() + 5 * 60_000L
        AlarmReceiver.scheduleSnooze(context, 12L, snoozeAt, "Snoozed", true, 60, "NONE", 30)

        val shadowAm = Shadows.shadowOf(context.getSystemService(AlarmManager::class.java))
        while (shadowAm.nextScheduledAlarm != null) { /* simulate reboot clearing AlarmManager */ }

        // Lock CE storage and trigger locked-boot re-arm
        val um = context.getSystemService(UserManager::class.java)
        Shadows.shadowOf(um).setUserUnlocked(false)
        assertFalse(DirectBootAlarmStore.isUserUnlocked(context))
        assertTrue(AlarmReschedulePolicy.shouldReschedule(Intent.ACTION_LOCKED_BOOT_COMPLETED))

        DirectBootAlarmStore.rearmAll(context)

        val triggers = shadowAm.scheduledAlarms.map { it.triggerAtMs }
        assertEquals(2, triggers.size)
        assertTrue(snoozeAt in triggers)
    }

    @Test
    fun alarmServiceRingsAndDismissesWhileUserLockedWithoutTouchingAnyCeRepository() {
        val um = context.getSystemService(UserManager::class.java)
        Shadows.shadowOf(um).setUserUnlocked(false)

        val service = Robolectric.buildService(AlarmService::class.java).get()
        // Any CE repository access while locked must fail the test immediately.
        service.preferencesRepository = dagger.Lazy { error("CE preferences touched while locked") }
        service.backupRepository = dagger.Lazy { error("CE backup touched while locked") }
        service.alarmRepository = dagger.Lazy { error("CE alarm DB touched while locked") }
        service.alarmScheduler = dagger.Lazy { error("CE scheduler touched while locked") }
        service.alarmEventRepository = dagger.Lazy { error("CE alarm events touched while locked") }
        service.userProfileRepository = dagger.Lazy { error("CE user profile touched while locked") }

        val fireIntent = Intent(context, AlarmService::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, 21L)
            putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, "Locked Wake")
            putExtra(AlarmReceiver.EXTRA_VIBRATION, false)
            putExtra(AlarmReceiver.EXTRA_GRADUAL_SECONDS, 0)
            putExtra(AlarmReceiver.EXTRA_CAPTCHA_TYPE, "MATH")
            putExtra(AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, 0)
        }
        service.onStartCommand(fireIntent, 0, 1)
        assertTrue(AlarmService.isAlarmFiring.value)

        service.onStartCommand(Intent(context, AlarmService::class.java).setAction("REQUEST_DISMISS"), 0, 2)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(AlarmService.AlarmPhase.DISMISSED, AlarmService.phase.value)
        assertFalse(AlarmService.isAlarmFiring.value)
    }
}
