package dev.vic41148.somn.core.notifications

import android.content.Context
import androidx.room.Room
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.usecase.nextWindDownFire
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindDownReminderSchedulerTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var scheduler: WindDownReminderScheduler

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        runBlocking { preferences.clearAll() }
        val sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        scheduler = WindDownReminderScheduler(context, sleepRepository, preferences)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .build()
        )
    }

    @After
    fun tearDown() {
        scheduler.cancel()
        runBlocking { preferences.clearAll() }
        database.close()
    }

    @Test
    fun nextWindDownFire_handlesBeforeExactAfterAndMidnightWrap() {
        // Bedtime 23:00 with 45m lead -> target 22:15.
        val before = LocalDateTime.of(2026, 3, 15, 21, 0)
        assertThat(nextWindDownFire(before, bedtimeMinutes = 23 * 60, leadMinutes = 45))
            .isEqualTo(LocalDateTime.of(2026, 3, 15, 22, 15))

        val exact = LocalDateTime.of(2026, 3, 15, 22, 15)
        assertThat(nextWindDownFire(exact, bedtimeMinutes = 23 * 60, leadMinutes = 45))
            .isEqualTo(LocalDateTime.of(2026, 3, 16, 22, 15))

        val after = LocalDateTime.of(2026, 3, 15, 22, 30)
        assertThat(nextWindDownFire(after, bedtimeMinutes = 23 * 60, leadMinutes = 45))
            .isEqualTo(LocalDateTime.of(2026, 3, 16, 22, 15))

        // Post-midnight bedtime 00:15 with 45m lead wraps cleanly to 23:30.
        val wrapNow = LocalDateTime.of(2026, 3, 15, 20, 0)
        assertThat(nextWindDownFire(wrapNow, bedtimeMinutes = 15, leadMinutes = 45))
            .isEqualTo(LocalDateTime.of(2026, 3, 15, 23, 30))

        // Null bedtime uses WIND_DOWN_FALLBACK_MINUTES (21:30) minus 45m lead -> 20:45.
        assertThat(nextWindDownFire(LocalDateTime.of(2026, 3, 15, 20, 0), bedtimeMinutes = null, leadMinutes = 45))
            .isEqualTo(LocalDateTime.of(2026, 3, 15, 20, 45))
        assertThat(nextWindDownFire(LocalDateTime.of(2026, 3, 15, 21, 0), bedtimeMinutes = null, leadMinutes = 45))
            .isEqualTo(LocalDateTime.of(2026, 3, 16, 20, 45))
    }

    @Test
    fun schedule_isNoOpWhenPreferenceDisabled() = runBlocking {
        preferences.updateWindDownReminder(false)

        scheduler.schedule(ExistingWorkPolicy.REPLACE)

        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(WindDownReminderScheduler.UNIQUE_WORK)
            .get()
        assertThat(infos).isEmpty()
    }

    @Test
    fun scheduleAndCancel_enqueueAndCancelUniqueWorkWhenEnabled() = runBlocking {
        preferences.updateWindDownReminder(true)

        scheduler.schedule(ExistingWorkPolicy.REPLACE)
        val wm = WorkManager.getInstance(context)
        val enqueued = wm.getWorkInfosForUniqueWork(WindDownReminderScheduler.UNIQUE_WORK).get()
        assertThat(enqueued).hasSize(1)
        assertThat(enqueued.first().state).isEqualTo(WorkInfo.State.ENQUEUED)

        scheduler.cancel()
        val cancelled = wm.getWorkInfosForUniqueWork(WindDownReminderScheduler.UNIQUE_WORK).get()
        assertThat(cancelled.single().state).isEqualTo(WorkInfo.State.CANCELLED)
    }
}
