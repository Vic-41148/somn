package dev.vic41148.somn.feature.alarm

import dev.vic41148.somn.feature.alarm.receiver.AlarmReschedulePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmReschedulePolicyTest {

    @Test
    fun `boot clock timezone and package-replaced events reschedule alarms`() {
        listOf(
            "android.intent.action.BOOT_COMPLETED",
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
            "android.intent.action.MY_PACKAGE_REPLACED",
            "android.intent.action.DATE_CHANGED"
        ).forEach { action ->
            assertTrue(
                "$action must recompute alarm triggers",
                AlarmReschedulePolicy.shouldReschedule(action)
            )
        }
    }

    @Test
    fun `unrelated or missing actions do not reschedule alarms`() {
        assertFalse(AlarmReschedulePolicy.shouldReschedule(null))
        assertFalse(
            AlarmReschedulePolicy.shouldReschedule("android.intent.action.USER_PRESENT")
        )
        assertFalse(
            AlarmReschedulePolicy.shouldReschedule("dev.vic41148.somn.action.START_TRACKING")
        )
    }
}
