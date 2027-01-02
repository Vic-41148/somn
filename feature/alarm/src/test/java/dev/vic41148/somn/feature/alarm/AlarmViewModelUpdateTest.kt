package dev.vic41148.somn.feature.alarm

import android.content.Context
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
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

/**
 * Editing a fired one-shot alarm (which the fire path disables in the DB) and
 * tapping Update must re-arm it: the edit screen loads the disabled row and saves
 * it back, so `updateAlarm` re-enables before persisting/scheduling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AlarmViewModelUpdateTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var alarmRepository: AlarmRepository

    private class FakeScheduler : AlarmScheduler {
        val scheduled = mutableListOf<Alarm>()
        val cancelledSnoozes = mutableListOf<Long>()
        override fun schedule(alarm: Alarm) { scheduled += alarm }
        override fun cancel(alarmId: Long) { }
        override fun cancelSnooze(alarmId: Long) { cancelledSnoozes += alarmId }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        alarmRepository = AlarmRepository(database.alarmDao())
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun updateAlarmReenablesFiredOneShot() {
        val scheduler = FakeScheduler()
        val viewModel = AlarmViewModel(
            context = context,
            alarmRepository = alarmRepository,
            alarmScheduler = scheduler,
            preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils())
        )

        val storedId = runBlocking {
            alarmRepository.createAlarm(
                Alarm(hour = 23, minute = 40, label = "old", isEnabled = false)
            )
        }

        viewModel.updateAlarm(
            Alarm(id = storedId, hour = 0, minute = 25, label = "new", isEnabled = false)
        )

        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (scheduler.scheduled.isNotEmpty()) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        runBlocking {
            val stored = alarmRepository.getAlarm(storedId)
            assertThat(stored).isNotNull()
            assertThat(stored!!.isEnabled).isTrue()
            assertThat(stored.hour).isEqualTo(0)
            assertThat(stored.minute).isEqualTo(25)
            assertThat(stored.label).isEqualTo("new")
        }
        assertThat(scheduler.scheduled).hasSize(1)
        assertThat(scheduler.scheduled.single().isEnabled).isTrue()
        assertThat(scheduler.cancelledSnoozes).containsExactly(storedId)
    }
}
