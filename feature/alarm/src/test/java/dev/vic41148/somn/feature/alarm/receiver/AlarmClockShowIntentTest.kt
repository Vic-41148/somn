package dev.vic41148.somn.feature.alarm.receiver

import android.app.AlarmManager
import android.content.Context
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Regression test for F-04: AlarmClockInfo.showIntent must launch the app's UI (an Activity
 * PendingIntent), never reuse the AlarmReceiver broadcast PendingIntent. Otherwise tapping
 * Android's Quick Settings next-alarm chip fires the alarm immediately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmClockShowIntentTest {

    private lateinit var context: Context
    private lateinit var alarmManager: AlarmManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    }

    @Test
    fun scheduleAlarm_showIntentIsActivityAndNotAlarmReceiverBroadcast() {
        val triggerAt = System.currentTimeMillis() + 3_600_000L
        AlarmReceiver.scheduleAlarm(
            context = context,
            alarmId = 7L,
            timeInMillis = triggerAt,
            label = "Work",
            vibration = true,
            gradualSeconds = 60,
            captchaType = "NONE",
            wakeWindowMinutes = 30
        )

        val shadowAm = shadowOf(alarmManager)
        val scheduled = shadowAm.scheduledAlarms.single()
        val showIntent = scheduled.showIntent
        assertThat(showIntent).isNotNull()
        assertThat(showIntent).isNotEqualTo(scheduled.operation)

        val shadowShow = shadowOf(showIntent)
        assertThat(shadowShow.isActivityIntent).isTrue()
        assertThat(shadowShow.isBroadcastIntent).isFalse()
        assertThat(shadowShow.savedIntent.component?.className)
            .isNotEqualTo(AlarmReceiver::class.java.name)
        assertThat(shadowShow.savedIntent.getBooleanExtra(AlarmReceiver.EXTRA_OPEN_ALARMS, false))
            .isTrue()
    }

    @Test
    fun scheduleSnooze_showIntentIsActivityAndNotAlarmReceiverBroadcast() {
        val triggerAt = System.currentTimeMillis() + 540_000L
        AlarmReceiver.scheduleSnooze(
            context = context,
            alarmId = 7L,
            timeInMillis = triggerAt,
            label = "Work",
            vibration = true,
            gradualSeconds = 60,
            captchaType = "NONE",
            wakeWindowMinutes = 30
        )

        val shadowAm = shadowOf(alarmManager)
        val scheduled = shadowAm.scheduledAlarms.single()
        val showIntent = scheduled.showIntent
        assertThat(showIntent).isNotNull()
        assertThat(showIntent).isNotEqualTo(scheduled.operation)

        val shadowShow = shadowOf(showIntent)
        assertThat(shadowShow.isActivityIntent).isTrue()
        assertThat(shadowShow.isBroadcastIntent).isFalse()
    }
}
