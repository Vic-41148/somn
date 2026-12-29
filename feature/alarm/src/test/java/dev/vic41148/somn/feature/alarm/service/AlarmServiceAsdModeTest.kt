package dev.vic41148.somn.feature.alarm.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Looper
import android.os.VibratorManager
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.AlarmEntity
import dev.vic41148.somn.core.data.database.entity.UserProfileEntity
import dev.vic41148.somn.core.data.repository.AlarmEventRepository
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AlarmServiceAsdModeTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var service: AlarmService
    private var alarmId = 0L

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: Uri.parse("content://settings/system/alarm_alert")
        ShadowMediaPlayer.addMediaInfo(
            DataSource.toDataSource(context, defaultUri),
            ShadowMediaPlayer.MediaInfo(60_000, 0)
        )
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        val preferences = SomnPreferencesRepository(context, encryption)
        val alarmRepo = AlarmRepository(database.alarmDao())
        val backupRepo = BackupRepository(
            context,
            preferences,
            database,
            PortableCrypto(),
            DatabaseKeyManager(context, encryption),
            NoopScheduler
        )
        runBlocking {
            alarmId = database.alarmDao().insert(
                AlarmEntity(hour = 7, minute = 0, label = "Sensory", isEnabled = true)
            )
        }
        service = Robolectric.buildService(AlarmService::class.java).get()
        service.alarmRepository = dagger.Lazy { alarmRepo }
        service.alarmEventRepository = dagger.Lazy { AlarmEventRepository(database.alarmEventDao()) }
        service.userProfileRepository = dagger.Lazy { UserProfileRepository(database.userProfileDao()) }
        service.preferencesRepository = dagger.Lazy { preferences }
        service.backupRepository = dagger.Lazy { backupRepo }
        service.alarmScheduler = dagger.Lazy { NoopScheduler }
    }

    @After
    fun tearDown() {
        runCatching { service.onDestroy() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        AlarmService.resetStaticStateForTest()
        database.close()
    }

    private fun fireAlarmWithoutVibrationFlag() {
        val settled = CountDownLatch(1)
        service.onStartAlarmSettledForTest = { settled.countDown() }
        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply {
                putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
                putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, "Sensory")
                putExtra(AlarmReceiver.EXTRA_VIBRATION, false)
                putExtra(AlarmReceiver.EXTRA_GRADUAL_SECONDS, 5)
            },
            0,
            1
        )
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!settled.await(10, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(settled.count).isEqualTo(0)
        service.onStartAlarmSettledForTest = null
    }

    @Test
    fun asdMode_suppressesSoundPlaybackAndForcesVibration() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(asdMode = true, onboardingCompleted = true))

        fireAlarmWithoutVibrationFlag()

        assertThat(AlarmService.isAlarmFiring.value).isTrue()
        assertThat(service.isSoundPlayingForTest).isFalse()
        val audioManager = context.getSystemService(AudioManager::class.java)
        assertThat(Shadows.shadowOf(audioManager).lastAudioFocusRequest).isNull()
        val vibrator = (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
            .defaultVibrator
        assertThat(Shadows.shadowOf(vibrator).isVibrating).isTrue()
    }

    @Test
    fun standardMode_startsSoundPlayback() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(asdMode = false, onboardingCompleted = true))

        fireAlarmWithoutVibrationFlag()

        assertThat(AlarmService.isAlarmFiring.value).isTrue()
        assertThat(service.isSoundPlayingForTest).isTrue()
    }
}
