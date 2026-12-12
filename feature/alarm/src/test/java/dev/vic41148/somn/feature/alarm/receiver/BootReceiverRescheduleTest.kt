package dev.vic41148.somn.feature.alarm.receiver

import android.app.AlarmManager
import android.content.Context
import dev.vic41148.somn.core.data.database.dao.AlarmDao
import dev.vic41148.somn.core.data.database.entity.AlarmEntity
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.feature.alarm.service.AlarmSchedulerImpl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.Calendar

/**
 * Verifies the reschedule body BootReceiver runs on boot/clock-change broadcasts: enabled
 * alarms read from the repository reach AlarmManager.setAlarmClock at the recomputed
 * instant. The Hilt-generated receiver glue itself (goAsync + policy check) is covered by
 * AlarmReschedulePolicyTest/AlarmManifestTest; this exercises DB -> scheduler -> AlarmManager.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BootReceiverRescheduleTest {

    private lateinit var context: Context
    private lateinit var shadowAlarmManager: ShadowAlarmManager

    private class FakeAlarmDao(
        private val enabled: List<AlarmEntity>
    ) : AlarmDao {
        override suspend fun insert(alarm: AlarmEntity): Long = alarm.id
        override suspend fun update(alarm: AlarmEntity) = Unit
        override suspend fun delete(alarm: AlarmEntity) = Unit
        override fun observeAll(): Flow<List<AlarmEntity>> = flowOf(enabled)
        override suspend fun getById(id: Long): AlarmEntity? =
            enabled.firstOrNull { it.id == id }
        override suspend fun getEnabledAlarms(): List<AlarmEntity> = enabled
        override suspend fun setEnabled(id: Long, enabled: Boolean) = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        shadowAlarmManager = Shadows.shadowOf(alarmManager)
    }

    @Test
    fun rescheduleArmsEnabledAlarmAtRecomputedTrigger() {
        val tomorrowWeekday = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
        }.get(Calendar.DAY_OF_WEEK)
        val entity = AlarmEntity(
            id = 42L,
            hour = 6,
            minute = 30,
            label = "test",
            isEnabled = true,
            repeatDays = tomorrowWeekday.toString(),
            wakeWindowMinutes = 30,
            snoozeDurationMinutes = 9,
            maxSnoozeCount = 3,
            soundUri = "",
            vibrationEnabled = true,
            gradualVolumeSeconds = 60,
            captchaType = "NONE"
        )
        val repository = AlarmRepository(FakeAlarmDao(listOf(entity)))
        val scheduler = AlarmSchedulerImpl(context)

        runBlocking { rescheduleEnabledAlarms(repository, scheduler) }

        val scheduled = shadowAlarmManager.nextScheduledAlarm
        assertNotNull("reschedule must hand an alarm to AlarmManager", scheduled)
        val cal = Calendar.getInstance().apply { timeInMillis = scheduled!!.triggerAtMs }
        assertEquals(tomorrowWeekday, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(6, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal.get(Calendar.MINUTE))
    }

    @Test
    fun rescheduleWithNoEnabledAlarmsSchedulesNothing() {
        val repository = AlarmRepository(FakeAlarmDao(emptyList()))
        val scheduler = AlarmSchedulerImpl(context)

        runBlocking { rescheduleEnabledAlarms(repository, scheduler) }

        assertEquals(null, shadowAlarmManager.nextScheduledAlarm)
    }
}
