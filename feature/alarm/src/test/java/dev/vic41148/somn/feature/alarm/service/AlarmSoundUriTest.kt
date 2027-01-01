package dev.vic41148.somn.feature.alarm.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.feature.alarm.AlarmViewModel
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AlarmSoundUriTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        DirectBootAlarmStore.clearAll(context)
        PendingSnoozeStore.clearAll(context)
    }

    @After
    fun tearDown() {
        DirectBootAlarmStore.clearAll(context)
        PendingSnoozeStore.clearAll(context)
    }

    @Test
    fun directBootAlarmStore_roundTripsSoundUriAndDefaultsLegacyJson() {
        val customUri = "content://media/internal/audio/media/42"
        DirectBootAlarmStore.save(
            context,
            Alarm(id = 10L, hour = 7, minute = 15, isEnabled = true, soundUri = customUri)
        )
        assertThat(DirectBootAlarmStore.get(context, 10L)?.soundUri).isEqualTo(customUri)

        // Legacy JSON stored before soundUri existed must default cleanly to "".
        val prefs = context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences("somn_direct_boot_alarms", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "alarm_11",
            """{"id":11,"hour":8,"minute":0,"label":"Old","repeatDays":[],"wakeWindowMinutes":30,"vibrationEnabled":true,"gradualVolumeSeconds":60,"captchaType":"NONE"}"""
        ).commit()
        assertThat(DirectBootAlarmStore.get(context, 11L)?.soundUri).isEmpty()
    }

    @Test
    fun pendingSnoozeStore_roundTripsSoundUriAndDefaultsLegacyJson() {
        val now = System.currentTimeMillis()
        val customUri = "content://media/internal/audio/media/99"
        PendingSnoozeStore.save(
            context,
            PendingSnoozeStore.PendingSnooze(
                alarmId = 5L,
                triggerAtMillis = now + 60_000L,
                label = "Snooze",
                vibration = true,
                gradualSeconds = 60,
                captchaType = "NONE",
                wakeWindowMinutes = 30,
                soundUri = customUri
            )
        )
        assertThat(PendingSnoozeStore.getActive(context, now).single().soundUri).isEqualTo(customUri)

        val prefs = context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences("somn_pending_snoozes", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "snooze_6",
            """{"alarmId":6,"triggerAtMillis":${now + 120_000L},"label":"Old","vibration":true,"gradualSeconds":60,"captchaType":"NONE","wakeWindowMinutes":30}"""
        ).commit()
        val loaded = PendingSnoozeStore.getActive(context, now).first { it.alarmId == 6L }
        assertThat(loaded.soundUri).isEmpty()
    }

    @Test
    fun buildServiceIntent_forwardsSoundUriExtra() {
        val customUri = "content://media/external/audio/media/7"
        val source = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, 3L)
            putExtra(AlarmReceiver.EXTRA_SOUND_URI, customUri)
        }
        val serviceIntent = AlarmReceiver.buildServiceIntent(context, source)
        assertThat(serviceIntent.getStringExtra(AlarmReceiver.EXTRA_SOUND_URI)).isEqualTo(customUri)
    }

    @Test
    fun resolveAlarmSoundCandidates_ordersAndDeduplicatesWithFallbacks() {
        val custom = Uri.parse("content://media/internal/audio/media/42")
        val defaultAlarm = Uri.parse("content://settings/system/alarm_alert")
        val defaultNotif = Uri.parse("content://settings/system/notification_sound")

        assertThat(
            resolveAlarmSoundCandidates(custom.toString(), defaultAlarm, defaultNotif)
        ).containsExactly(custom, defaultAlarm, defaultNotif).inOrder()

        assertThat(
            resolveAlarmSoundCandidates(defaultAlarm.toString(), defaultAlarm, defaultNotif)
        ).containsExactly(defaultAlarm, defaultNotif).inOrder()

        assertThat(
            resolveAlarmSoundCandidates("   ", defaultAlarm, defaultNotif)
        ).containsExactly(defaultAlarm, defaultNotif).inOrder()
    }

    @Test
    fun createAlarm_persistsAndSchedulesCustomSoundUri() {
        val database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = AlarmRepository(database.alarmDao())
            val scheduled = mutableListOf<Alarm>()
            val scheduler = object : AlarmScheduler {
                override fun schedule(alarm: Alarm) { scheduled += alarm }
                override fun cancel(alarmId: Long) = Unit
                override fun cancelSnooze(alarmId: Long) = Unit
            }
            val vm = AlarmViewModel(
                context = context,
                alarmRepository = repo,
                alarmScheduler = scheduler,
                preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils())
            )
            val customUri = "content://media/internal/audio/media/42"

            vm.createAlarm(hour = 6, minute = 45, label = "Custom", soundUri = customUri)

            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (scheduled.isNotEmpty()) break
                Thread.sleep(25)
            }

            assertThat(scheduled).hasSize(1)
            assertThat(scheduled.single().soundUri).isEqualTo(customUri)
            runBlocking {
                assertThat(repo.getAlarm(scheduled.single().id)?.soundUri).isEqualTo(customUri)
            }
        } finally {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            database.close()
        }
    }
}
