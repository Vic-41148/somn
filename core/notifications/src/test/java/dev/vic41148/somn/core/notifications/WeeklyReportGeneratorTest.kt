package dev.vic41148.somn.core.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.work.Configuration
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
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepStage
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
class WeeklyReportGeneratorTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var sleepRepository: SleepRepository
    private lateinit var notificationEngine: NotificationEngine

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
        notificationEngine = NotificationEngine(context)

        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker? = when (workerClassName) {
                WeeklyReportGenerator::class.java.name -> WeeklyReportGenerator(
                    appContext,
                    workerParameters,
                    sleepRepository,
                    preferences,
                    notificationEngine
                )
                else -> null
            }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build()
        )
    }

    @After
    fun tearDown() {
        runBlocking { preferences.clearAll() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    private fun runReportWorker(): String {
        val wm = WorkManager.getInstance(context)
        val req = OneTimeWorkRequestBuilder<WeeklyReportGenerator>().build()
        wm.enqueue(req).result.get()
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val info = wm.getWorkInfoById(req.id).get()
            if (info != null && info.state.isFinished) break
            Thread.sleep(20)
        }
        val info = wm.getWorkInfoById(req.id).get()!!
        assertThat(info.state).isEqualTo(WorkInfo.State.SUCCEEDED)
        val nm = context.getSystemService(NotificationManager::class.java)
        val notif = Shadows.shadowOf(nm).getNotification(2002)!!
        return notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    }

    private suspend fun insertNight(
        score: Int,
        efficiency: Float,
        flatTracked: Boolean = false,
        sessionType: SessionType = SessionType.MAIN_SLEEP
    ) {
        val now = System.currentTimeMillis()
        val id = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 2 * 86_400_000L,
                endTimeMillis = now - 2 * 86_400_000L + 7 * 3_600_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                sleepEfficiency = efficiency,
                deepSleepPercent = if (flatTracked) 0f else 20f,
                lightSleepPercent = if (flatTracked) 0f else 60f,
                remSleepPercent = if (flatTracked) 0f else 20f,
                sleepScore = score,
                isCompleted = true,
                sessionType = sessionType.name,
                timezoneId = "UTC"
            )
        )
        if (flatTracked) {
            database.sleepEpochDao().insert(
                SleepEpochEntity(
                    sessionId = id,
                    timestampMillis = now - 2 * 86_400_000L,
                    stage = SleepStage.UNKNOWN.name,
                    movementMagnitude = 0.0005f
                )
            )
        }
    }

    @Test
    fun showStreaksScoresFalse_omitsScoreAndTrendWhileKeepingDurationAndEfficiency() = runBlocking {
        preferences.updateShowStreaksScores(false)
        insertNight(score = 88, efficiency = 92f)

        val text = runReportWorker()
        assertThat(text).contains("1 nights tracked")
        assertThat(text).contains("7h 0m")
        assertThat(text).contains("92%")
        assertThat(text).doesNotContain("Average score")
        assertThat(text).doesNotContain("Great week")
    }

    @Test
    fun showStreaksScoresTrue_usesAlignedFourBandTrendsAndSkipsUnestimatedEfficiency() = runBlocking {
        preferences.updateShowStreaksScores(true)

        insertNight(score = 85, efficiency = 90f)
        assertThat(runReportWorker()).contains("Great week of showing up.")

        database.clearAllTables()
        insertNight(score = 65, efficiency = 90f)
        assertThat(runReportWorker()).contains("Solid week.")

        database.clearAllTables()
        insertNight(score = 45, efficiency = 100f, flatTracked = true)
        val fairText = runReportWorker()
        assertThat(fairText).contains("Fair week.")
        assertThat(fairText).doesNotContain("100%")

        database.clearAllTables()
        insertNight(score = 30, efficiency = 90f)
        assertThat(runReportWorker()).contains("Recovering week.")
    }

    @Test
    fun diaryOnlyWeek_usesNoScoreSummaryWithoutSyntheticScoreOrEfficiency() = runBlocking {
        preferences.updateShowStreaksScores(true)
        insertNight(score = 88, efficiency = 92f, sessionType = SessionType.DIARY)

        val text = runReportWorker()
        // Duration still counts; the synthetic diary score and self-reported
        // efficiency must not produce an "88, Great week, 92%" announcement.
        assertThat(text).contains("7h 0m")
        assertThat(text).doesNotContain("Average score")
        assertThat(text).doesNotContain("Great week")
        assertThat(text).doesNotContain("92%")
    }
}
