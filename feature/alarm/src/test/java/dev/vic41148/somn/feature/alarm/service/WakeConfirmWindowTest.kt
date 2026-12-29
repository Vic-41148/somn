package dev.vic41148.somn.feature.alarm.service

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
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
import dev.vic41148.somn.core.domain.model.AlarmEventType
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import kotlinx.coroutines.flow.first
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

/**
 * Regression tests for F-32: Settings Wake-Up Verification timeout (seconds) must not be
 * overwritten by an alarm's smart-wake window (30 minutes), and the re-ring deadline is
 * armed via AlarmManager so Doze cannot freeze it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class WakeConfirmWindowTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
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
        preferences = SomnPreferencesRepository(context, encryption)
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
                AlarmEntity(hour = 7, minute = 0, label = "Morning", isEnabled = true, wakeWindowMinutes = 30)
            )
            preferences.updateWakeVerificationEnabled(true)
            preferences.updateWakeVerificationWindowSeconds(15)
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

    @Test
    fun `request dismiss uses 15s preference instead of 30m smart wake window and arms AlarmManager`() {
        assertThat(resolveWakeVerificationWindowSeconds(15)).isEqualTo(15)

        val beforeStart = System.currentTimeMillis()
        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply {
                putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
                putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, "Morning")
                putExtra(AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, 30)
                putExtra(AlarmReceiver.EXTRA_VIBRATION, false)
            },
            0,
            1
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply { action = "REQUEST_DISMISS" },
            0,
            2
        )
        val deadlineWait = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadlineWait) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (AlarmService.phase.value == AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        assertThat(AlarmService.phase.value).isEqualTo(AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION)
        val remainingMs = (AlarmService.wakeConfirmDeadlineMillis.value ?: 0L) - beforeStart
        assertThat(remainingMs).isAtLeast(10_000L)
        assertThat(remainingMs).isAtMost(25_000L)

        val shadowAm = Shadows.shadowOf(context.getSystemService(AlarmManager::class.java))
        assertThat(shadowAm.scheduledAlarms).isNotEmpty()

        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply { action = "CONFIRM_AWAKE" },
            0,
            3
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(AlarmService.phase.value).isEqualTo(AlarmService.AlarmPhase.DISMISSED)
    }

    private fun waitForAlarmStart(trigger: () -> Unit) {
        val settled = CountDownLatch(1)
        service.onStartAlarmSettledForTest = { settled.countDown() }
        trigger()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!settled.await(10, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(settled.count).isEqualTo(0)
        service.onStartAlarmSettledForTest = null
    }

    private fun waitForPhase(expected: AlarmService.AlarmPhase) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (AlarmService.phase.value != expected && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(AlarmService.phase.value).isEqualTo(expected)
    }

    @Test
    fun `wake confirm expiry rerings before cap and dismisses as missed at exact cap`() {
        waitForAlarmStart {
            service.onStartCommand(
                Intent(context, AlarmService::class.java).apply {
                    putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
                    putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, "Morning")
                    putExtra(AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, 30)
                    putExtra(AlarmReceiver.EXTRA_VIBRATION, false)
                },
                0,
                1
            )
        }

        // Attempts 1..(MAX - 1) must re-ring, never dismiss early.
        repeat(AlarmService.MAX_WAKE_CONFIRM_ATTEMPTS - 1) { attemptIdx ->
            val beforeEpisode = service.currentEpisodeForTest
            service.onStartCommand(
                Intent(context, AlarmService::class.java).apply { action = "REQUEST_DISMISS" },
                0,
                10 + attemptIdx * 2
            )
            waitForPhase(AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION)

            waitForAlarmStart {
                service.onStartCommand(
                    Intent(context, AlarmService::class.java).apply {
                        action = AlarmService.ACTION_WAKE_CONFIRM_EXPIRED
                        putExtra(AlarmService.EXTRA_WAKE_CONFIRM_EPISODE, beforeEpisode)
                    },
                    0,
                    11 + attemptIdx * 2
                )
            }
            assertThat(AlarmService.phase.value).isEqualTo(AlarmService.AlarmPhase.FIRING)
            assertThat(AlarmService.isAlarmFiring.value).isTrue()
        }

        // Exact cap attempt must dismiss outright and record a MISSED event.
        val finalEpisode = service.currentEpisodeForTest
        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply { action = "REQUEST_DISMISS" },
            0,
            100
        )
        waitForPhase(AlarmService.AlarmPhase.AWAITING_WAKE_CONFIRMATION)

        service.onStartCommand(
            Intent(context, AlarmService::class.java).apply {
                action = AlarmService.ACTION_WAKE_CONFIRM_EXPIRED
                putExtra(AlarmService.EXTRA_WAKE_CONFIRM_EPISODE, finalEpisode)
            },
            0,
            101
        )
        waitForPhase(AlarmService.AlarmPhase.DISMISSED)
        assertThat(AlarmService.isAlarmFiring.value).isFalse()

        val missedDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var hasMissed = false
        while (System.nanoTime() < missedDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val events = runBlocking { database.alarmEventDao().observeByAlarm(alarmId).first() }
            if (events.any { it.type == AlarmEventType.MISSED.name }) {
                hasMissed = true
                break
            }
            Thread.yield()
        }
        assertThat(hasMissed).isTrue()
    }
}
