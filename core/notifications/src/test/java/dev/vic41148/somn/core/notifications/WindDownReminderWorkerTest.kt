package dev.vic41148.somn.core.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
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
 * Regression test for F-31: running WindDownReminderWorker inside real WorkManager must
 * post notification 2003 and chain the next night without self-cancelling mid-execution.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class WindDownReminderWorkerTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var sleepRepository: SleepRepository
    private lateinit var scheduler: WindDownReminderScheduler

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        scheduler = WindDownReminderScheduler(context, sleepRepository, preferences)
        val notificationEngine = NotificationEngine(context)

        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker? = when (workerClassName) {
                WindDownReminderWorker::class.java.name -> WindDownReminderWorker(
                    appContext,
                    workerParameters,
                    sleepRepository,
                    preferences,
                    notificationEngine,
                    scheduler
                )
                else -> null
            }
        }
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .setWorkerFactory(factory)
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun `wind down worker posts notification 2003 and chains next work without self cancelling`() = runBlocking {
        preferences.updateWindDownReminder(true)

        val wm = WorkManager.getInstance(context)
        val request = OneTimeWorkRequestBuilder<WindDownReminderWorker>().build()
        wm.enqueueUniqueWork(
            WindDownReminderScheduler.UNIQUE_WORK,
            ExistingWorkPolicy.REPLACE,
            request
        ).result.get()

        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val info = wm.getWorkInfoById(request.id).get()
            if (info != null && info.state.isFinished) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        val firstInfo = wm.getWorkInfoById(request.id).get()!!
        assertThat(firstInfo.state).isEqualTo(WorkInfo.State.SUCCEEDED)

        val nm = context.getSystemService(NotificationManager::class.java)
        val posted = Shadows.shadowOf(nm).allNotifications
        assertThat(posted).hasSize(1)
        val notification = Shadows.shadowOf(nm).getNotification(2003)
        assertThat(notification).isNotNull()
        assertThat(notification!!.channelId).isEqualTo(NotificationEngine.CHANNEL_REMINDERS)
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            .isEqualTo(context.getString(R.string.notification_wind_down_title))
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            .isEqualTo(context.getString(R.string.notification_wind_down))
        assertThat(notification.flags and Notification.FLAG_AUTO_CANCEL).isNotEqualTo(0)

        val chain = wm.getWorkInfosForUniqueWork(WindDownReminderScheduler.UNIQUE_WORK).get()
        assertThat(chain.any { it.id != request.id && it.state == WorkInfo.State.ENQUEUED }).isTrue()
    }
}
