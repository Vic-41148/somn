package dev.vic41148.somn.feature.alarm.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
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
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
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
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/**
 * Regression tests for F-06:
 * 1. Overlapping alarm fires must stop/release the prior episode's MediaPlayer and
 *    abandon its exclusive AudioFocusRequest before starting the new episode.
 * 2. A stale SNOOZE coroutine from an earlier episode must not call stopSelf()
 *    after a newer alarm episode has already started.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AlarmServiceOverlapTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var service: AlarmService
    private lateinit var audioManager: AudioManager
    private var alarm1Id = 0L
    private var alarm2Id = 0L

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        audioManager = context.getSystemService(AudioManager::class.java)
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: Uri.parse("content://settings/system/alarm_alert")
        ShadowMediaPlayer.addMediaInfo(
            DataSource.toDataSource(context, defaultUri),
            ShadowMediaPlayer.MediaInfo(60_000, 0)
        )
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val preferences = SomnPreferencesRepository(context, EncryptionUtils())
        val backupRepository = BackupRepository(
            context,
            preferences,
            database,
            PortableCrypto(),
            DatabaseKeyManager(context, EncryptionUtils()),
            NoopScheduler
        )

        service = Robolectric.buildService(AlarmService::class.java).get()
        service.preferencesRepository = dagger.Lazy { preferences }
        service.backupRepository = dagger.Lazy { backupRepository }
        service.alarmRepository = dagger.Lazy { AlarmRepository(database.alarmDao()) }
        service.alarmScheduler = dagger.Lazy { NoopScheduler }
        service.alarmEventRepository = dagger.Lazy { AlarmEventRepository(database.alarmEventDao()) }
        service.userProfileRepository = dagger.Lazy { UserProfileRepository(database.userProfileDao()) }

        runBlocking {
            preferences.updateWakeVerificationEnabled(false)
            alarm1Id = database.alarmDao().insert(AlarmEntity(hour = 7, minute = 0, label = "first"))
            alarm2Id = database.alarmDao().insert(AlarmEntity(hour = 7, minute = 1, label = "second"))
        }
    }

    @After
    fun tearDown() {
        runCatching { service.onDestroy() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun overlappingAlarms_abandonPriorAudioFocusAndReleasePriorPlayer() {
        val shadowAudio = Shadows.shadowOf(audioManager)
        shadowAudio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        fireAlarm(alarm1Id, startId = 1)
        assertThat(pumpUntil(3_000) { shadowAudio.lastAudioFocusRequest?.audioFocusRequest != null }).isTrue()
        val firstRequest = shadowAudio.lastAudioFocusRequest!!.audioFocusRequest!!

        fireAlarm(alarm2Id, startId = 2)
        assertThat(pumpUntil(3_000) {
            shadowAudio.lastAbandonedAudioFocusRequest == firstRequest &&
                shadowAudio.lastAudioFocusRequest?.audioFocusRequest != firstRequest
        }).isTrue()
        val secondRequest = shadowAudio.lastAudioFocusRequest!!.audioFocusRequest!!
        assertThat(shadowAudio.lastAbandonedAudioFocusRequest).isEqualTo(firstRequest)
        assertThat(secondRequest).isNotEqualTo(firstRequest)

        service.onStartCommand(Intent(context, AlarmService::class.java).setAction("DISMISS"), 0, 3)
        assertThat(pumpUntil(3_000) {
            AlarmService.phase.value == AlarmService.AlarmPhase.DISMISSED &&
                shadowAudio.lastAbandonedAudioFocusRequest == secondRequest
        }).isTrue()
    }

    @Test
    fun staleSnooze_doesNotStopNewerAlarmEpisode() {
        fireAlarm(alarm1Id, startId = 1)
        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply {
                action = "SNOOZE"
                putExtra("snooze_minutes", 9)
            },
            0,
            2
        )
        // Alarm 2 starts before Alarm 1's snooze coroutine finishes reading Room.
        fireAlarm(alarm2Id, startId = 3)

        pumpFor(1_500)

        assertThat(AlarmService.phase.value).isEqualTo(AlarmService.AlarmPhase.FIRING)
        assertThat(AlarmService.isAlarmFiring.value).isTrue()
        assertThat(Shadows.shadowOf(service).isStoppedBySelf).isFalse()
    }

    private fun fireAlarm(alarmId: Long, startId: Int) {
        val intent = Intent(context, AlarmService::class.java).apply {
            action = "FIRE"
            putExtra("alarm_id", alarmId)
            putExtra("alarm_label", "alarm-$alarmId")
            putExtra("vibration", false)
            putExtra("gradual_seconds", 1)
            putExtra("captcha_type", "NONE")
            putExtra("wake_window_minutes", 0)
        }
        service.onStartCommand(intent, 0, startId)
    }

    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    private fun pumpFor(durationMs: Long) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(durationMs)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
