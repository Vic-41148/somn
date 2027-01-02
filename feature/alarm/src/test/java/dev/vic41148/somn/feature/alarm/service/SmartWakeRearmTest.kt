package dev.vic41148.somn.feature.alarm.service

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.AlarmEntity
import dev.vic41148.somn.core.data.repository.AlarmEventRepository
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.Calendar

/**
 * Regression test for F-05: when smart wake fires a repeating alarm early (before its set
 * wall-clock time), AlarmService must re-arm the NEXT repeating occurrence rather than
 * re-arming today's set time minutes later.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SmartWakeRearmTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var service: AlarmService
    private lateinit var alarmManager: AlarmManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scheduler = AlarmSchedulerImpl(context)
        val preferences = SomnPreferencesRepository(context, EncryptionUtils())
        val backupRepository = BackupRepository(
            context,
            preferences,
            database,
            PortableCrypto(),
            DatabaseKeyManager(context, EncryptionUtils()),
            scheduler
        )

        service = Robolectric.buildService(AlarmService::class.java).get()
        service.preferencesRepository = dagger.Lazy { preferences }
        service.backupRepository = dagger.Lazy { backupRepository }
        service.alarmRepository = dagger.Lazy { AlarmRepository(database.alarmDao()) }
        service.alarmScheduler = dagger.Lazy { scheduler }
        service.alarmEventRepository = dagger.Lazy { AlarmEventRepository(database.alarmEventDao()) }
        service.userProfileRepository = dagger.Lazy { UserProfileRepository(database.userProfileDao()) }
    }

    @After
    fun tearDown() {
        runCatching { service.onDestroy() }
        database.close()
    }

    @Test
    fun smartWakeEarlyFire_rearmsNextWeekNotMinutesLater() {
        val now = System.currentTimeMillis()
        val setCal = Calendar.getInstance().apply {
            timeInMillis = now + 20 * 60_000L
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayOfWeek = setCal.get(Calendar.DAY_OF_WEEK)
        val alarmId = runBlocking {
            database.alarmDao().insert(
                AlarmEntity(
                    hour = setCal.get(Calendar.HOUR_OF_DAY),
                    minute = setCal.get(Calendar.MINUTE),
                    label = "Morning",
                    isEnabled = true,
                    repeatDays = dayOfWeek.toString(),
                    wakeWindowMinutes = 30
                )
            )
        }

        val smartWakeIntent = Intent(context, AlarmService::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, "Smart Wake")
            putExtra(AlarmReceiver.EXTRA_VIBRATION, false)
            putExtra(AlarmReceiver.EXTRA_GRADUAL_SECONDS, 0)
            putExtra(AlarmReceiver.EXTRA_CAPTCHA_TYPE, "NONE")
            putExtra(AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, 30)
            putExtra(AlarmReceiver.EXTRA_SCHEDULED_TRIGGER_MILLIS, setCal.timeInMillis)
            putExtra(AlarmReceiver.EXTRA_FIRED_BY_SMART_WAKE, true)
        }
        service.onStartCommand(smartWakeIntent, 0, 1)

        val shadowAm = Shadows.shadowOf(alarmManager)
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (shadowAm.scheduledAlarms.isEmpty() && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        assertThat(shadowAm.scheduledAlarms).hasSize(1)
        val nextTrigger = shadowAm.scheduledAlarms.single().triggerAtMs
        assertThat(nextTrigger - setCal.timeInMillis).isGreaterThan(24L * 60 * 60 * 1000L)
    }
}
