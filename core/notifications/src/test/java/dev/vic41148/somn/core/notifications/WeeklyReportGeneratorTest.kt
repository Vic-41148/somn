package dev.vic41148.somn.core.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.SleepRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeeklyReportGeneratorTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var notificationEngine: NotificationEngine

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        notificationEngine = NotificationEngine(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun buildWorker(): WeeklyReportGenerator {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = WeeklyReportGenerator(
                appContext,
                workerParameters,
                sleepRepository,
                notificationEngine
            )
        }
        return TestListenableWorkerBuilder<WeeklyReportGenerator>(context)
            .setWorkerFactory(factory)
            .build()
    }

    @Test
    fun emptyWindow_postsEncouragementOnReportsChannelWithId2002() = runBlocking {
        val result = buildWorker().doWork()
        assertThat(result).isEqualTo(ListenableWorker.Result.success())

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = Shadows.shadowOf(nm).allNotifications
        assertThat(posted).hasSize(1)
        val n = posted.single()
        assertThat(n.channelId).isEqualTo(NotificationEngine.CHANNEL_REPORTS)
        assertThat(n.extras.getString(Notification.EXTRA_TITLE))
            .isEqualTo(context.getString(R.string.notification_weekly_title))
        assertThat(n.extras.getString(Notification.EXTRA_TEXT))
            .isEqualTo(context.getString(R.string.notification_weekly_empty))
    }

    @Test
    fun scoredSessions_ignoreSessionsOlderThanSevenDaysAndComputeExactSummary() = runBlocking {
        val now = System.currentTimeMillis()
        // Within last 7 days: 2 sessions (scores 80 & 90 -> avg 85 "great", durations 420 & 480 -> 450 = 7h 30m, eff 86 & 94 -> 90%)
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - TimeUnit.DAYS.toMillis(2),
                endTimeMillis = now - TimeUnit.DAYS.toMillis(2) + TimeUnit.MINUTES.toMillis(420),
                sleepDurationMinutes = 420,
                timeInBedMinutes = 450,
                sleepEfficiency = 86f,
                sleepScore = 80,
                isCompleted = true
            )
        )
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - TimeUnit.DAYS.toMillis(1),
                endTimeMillis = now - TimeUnit.DAYS.toMillis(1) + TimeUnit.MINUTES.toMillis(480),
                sleepDurationMinutes = 480,
                timeInBedMinutes = 510,
                sleepEfficiency = 94f,
                sleepScore = 90,
                isCompleted = true
            )
        )
        // Older than 7 days: must be excluded from weekly average.
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - TimeUnit.DAYS.toMillis(10),
                endTimeMillis = now - TimeUnit.DAYS.toMillis(10) + TimeUnit.MINUTES.toMillis(180),
                sleepDurationMinutes = 180,
                timeInBedMinutes = 300,
                sleepEfficiency = 50f,
                sleepScore = 20,
                isCompleted = true
            )
        )

        val result = buildWorker().doWork()
        assertThat(result).isEqualTo(ListenableWorker.Result.success())

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = Shadows.shadowOf(nm).getNotification(2002)
        assertThat(posted).isNotNull()
        assertThat(posted.channelId).isEqualTo(NotificationEngine.CHANNEL_REPORTS)
        val expectedBody = context.getString(
            R.string.notification_weekly_summary,
            2,
            85,
            7,
            30,
            90,
            context.getString(R.string.notification_weekly_trend_great)
        )
        assertThat(posted.extras.getString(Notification.EXTRA_TEXT)).isEqualTo(expectedBody)
    }

    @Test
    fun lowScoreWindow_selectsRecoveringTrendCopy() = runBlocking {
        val now = System.currentTimeMillis()
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - TimeUnit.DAYS.toMillis(1),
                endTimeMillis = now - TimeUnit.DAYS.toMillis(1) + TimeUnit.MINUTES.toMillis(300),
                sleepDurationMinutes = 300,
                timeInBedMinutes = 400,
                sleepEfficiency = 75f,
                sleepScore = 45,
                isCompleted = true
            )
        )

        val result = buildWorker().doWork()
        assertThat(result).isEqualTo(ListenableWorker.Result.success())

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val text = Shadows.shadowOf(nm).getNotification(2002).extras.getString(Notification.EXTRA_TEXT)
        assertThat(text).contains(context.getString(R.string.notification_weekly_trend_recovering))
    }
}
