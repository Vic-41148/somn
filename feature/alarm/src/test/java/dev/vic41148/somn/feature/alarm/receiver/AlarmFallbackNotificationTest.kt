package dev.vic41148.somn.feature.alarm.receiver

import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import dev.vic41148.somn.feature.alarm.service.AlarmService
import dev.vic41148.somn.feature.alarm.ui.AlarmActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmFallbackNotificationTest {

    @Test
    fun fallbackNotificationCarriesStartExtrasOnBodyAndFullScreenIntents() {
        val base = RuntimeEnvironment.getApplication()
        val throwingContext = object : ContextWrapper(base) {
            override fun startForegroundService(service: Intent?): ComponentName? {
                throw SecurityException("Simulated background FGS restriction")
            }
        }
        val fireIntent = Intent(base, AlarmReceiver::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, 77L)
            putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, "Morning")
            putExtra(AlarmReceiver.EXTRA_CAPTCHA_TYPE, "MATH")
            putExtra(AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, 20)
        }

        AlarmReceiver().onReceive(throwingContext, fireIntent)

        val nm = base.getSystemService(NotificationManager::class.java)
        val notif = Shadows.shadowOf(nm).getNotification(AlarmService.NOTIFICATION_ID)
        assertNotNull("Fallback notification must be posted", notif)

        val contentIntent = Shadows.shadowOf(notif!!.contentIntent).savedIntent
        val fullScreenIntent = Shadows.shadowOf(notif.fullScreenIntent).savedIntent
        assertEquals(AlarmActivity::class.java.name, contentIntent.component?.className)
        assertEquals(AlarmActivity::class.java.name, fullScreenIntent.component?.className)
        assertTrue(contentIntent.getBooleanExtra(AlarmReceiver.EXTRA_START_FROM_FALLBACK, false))
        assertTrue(fullScreenIntent.getBooleanExtra(AlarmReceiver.EXTRA_START_FROM_FALLBACK, false))
        assertEquals(77L, contentIntent.getLongExtra(AlarmReceiver.EXTRA_ALARM_ID, -1L))
        assertEquals("MATH", contentIntent.getStringExtra(AlarmReceiver.EXTRA_CAPTCHA_TYPE))
        assertTrue(Shadows.shadowOf(notif.actions[0].actionIntent).isForegroundServiceIntent)
    }

    @Test
    fun alarmActivityIdleGuardAllowsFallbackLaunchAndBlocksStrayIdleLaunch() {
        assertFalse(
            AlarmActivity.shouldFinishOnIdle(
                isAlarmFiring = false,
                phase = AlarmService.AlarmPhase.FIRING,
                startFromFallback = true
            )
        )
        assertTrue(
            AlarmActivity.shouldFinishOnIdle(
                isAlarmFiring = false,
                phase = AlarmService.AlarmPhase.FIRING,
                startFromFallback = false
            )
        )
        assertFalse(
            AlarmActivity.shouldFinishOnIdle(
                isAlarmFiring = false,
                phase = AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION,
                startFromFallback = false
            )
        )
    }
}
