package dev.vic41148.somn.feature.alarm.service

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

/**
 * Exercises the real [AlarmService] dismiss wiring under Robolectric: the
 * REQUEST_DISMISS intent must reach the full dismiss, but a dismiss that was
 * suspended (reading prefs) while a NEWER alarm started on the same service
 * instance must not stop that newer alarm (S1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AlarmServiceDismissTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var service: AlarmService
    private var alarm1Id: Long = 0L
    private var alarm2Id: Long = 0L

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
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

        // No create(): AlarmService is an @AndroidEntryPoint whose generated
        // onCreate demands a Hilt application. The dismiss paths under test only
        // need the injected fields (set below) and onStartCommand calls.
        service = Robolectric.buildService(AlarmService::class.java).get()
        service.preferencesRepository = dagger.Lazy { preferences }
        service.backupRepository = dagger.Lazy { backupRepository }
        service.alarmRepository = dagger.Lazy { AlarmRepository(database.alarmDao()) }
        service.alarmScheduler = dagger.Lazy { NoopScheduler }
        service.alarmEventRepository = dagger.Lazy { AlarmEventRepository(database.alarmEventDao()) }
        service.userProfileRepository = dagger.Lazy { UserProfileRepository(database.userProfileDao()) }

        runBlocking {
            // Default is wake-verification ON, which routes REQUEST_DISMISS into
            // the confirmation window instead of the full dismiss under test.
            preferences.updateWakeVerificationEnabled(false)
            alarm1Id = database.alarmDao().insert(
                AlarmEntity(hour = 7, minute = 0, label = "first")
            )
            alarm2Id = database.alarmDao().insert(
                AlarmEntity(hour = 7, minute = 5, label = "second")
            )
        }
    }

    @After
    fun tearDown() {
        runCatching { service.onDestroy() }
        database.close()
    }

    @Test
    fun requestDismissWithoutANewerAlarmDismisses() {
        startAlarm(alarm1Id, startId = 1)
        assertThat(AlarmService.phase.value).isEqualTo(AlarmService.AlarmPhase.FIRING)

        requestDismiss(startId = 2)

        // Control: the same pumping must reach the full dismiss when no newer
        // episode intervenes — this is what proves the wiring is exercised.
        assertThat(pumpUntil(5_000) { AlarmService.phase.value == AlarmService.AlarmPhase.DISMISSED }).isTrue()
    }

    @Test
    fun staleRequestDismissDoesNotStopANewerAlarm() {
        startAlarm(alarm1Id, startId = 1)
        // The dismiss coroutine is posted to the (paused) main looper; it has not
        // read prefs yet when the second alarm starts on this same instance.
        requestDismiss(startId = 2)
        startAlarm(alarm2Id, startId = 3)

        // Pump long enough for the suspended dismiss to resume and make its
        // decision (the control test above shows this completes within the window).
        pumpFor(2_500)

        assertThat(AlarmService.phase.value).isEqualTo(AlarmService.AlarmPhase.FIRING)
        assertThat(Shadows.shadowOf(service).isStoppedBySelf).isFalse()
    }

    private fun startAlarm(alarmId: Long, startId: Int) {
        val intent = Intent(context, AlarmService::class.java).apply {
            action = "FIRE"
            putExtra("alarm_id", alarmId)
            putExtra("alarm_label", "alarm")
            putExtra("vibration", true)
            putExtra("gradual_seconds", 0)
            putExtra("captcha_type", "NONE")
            putExtra("wake_window_minutes", 0)
        }
        service.onStartCommand(intent, 0, startId)
    }

    private fun requestDismiss(startId: Int) {
        val intent = Intent(context, AlarmService::class.java).setAction("REQUEST_DISMISS")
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
