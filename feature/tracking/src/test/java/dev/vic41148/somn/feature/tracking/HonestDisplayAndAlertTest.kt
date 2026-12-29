package dev.vic41148.somn.feature.tracking

import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.PostpartumFragmentationUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import dev.vic41148.somn.core.notifications.DeepSleepAlertNotifier
import dev.vic41148.somn.core.notifications.HormonalPhaseNotifier
import dev.vic41148.somn.core.notifications.NotificationEngine
import dev.vic41148.somn.core.notifications.PPDRiskNotifier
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class HonestDisplayAndAlertTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()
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
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    private fun newViewModel(): SleepTrackingViewModel {
        val hcManager = HealthConnectManager(context)
        val hcRepo = HealthConnectRepository(hcManager, sleepRepository)
        val hcSync = HealthConnectSync(
            HealthConnectGatewayImpl(hcManager, hcRepo),
            sleepRepository,
            preferences
        )
        val engine = NotificationEngine(context)
        return SleepTrackingViewModel(
            appContext = context,
            sleepRepository = sleepRepository,
            userProfileRepository = UserProfileRepository(database.userProfileDao()),
            preferencesRepository = preferences,
            healthConnectRepository = hcRepo,
            healthConnectSync = hcSync,
            alarmRepository = AlarmRepository(database.alarmDao()),
            calculateScore = CalculateSleepScoreUseCase(),
            classifyStage = ClassifySleepStageUseCase(),
            fragmentationUseCase = PostpartumFragmentationUseCase(),
            deepSleepAlertNotifier = DeepSleepAlertNotifier(engine),
            hormonalPhaseNotifier = HormonalPhaseNotifier(engine),
            ppdRiskNotifier = PPDRiskNotifier(engine)
        )
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "core/domain/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun flatTrackedNight_doesNotFireDeepSleepAlert() = runBlocking {
        val now = System.currentTimeMillis()
        val start = now - 6 * 3600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        // 15 flat-movement epochs -> adaptive classifier marks all non-awake UNKNOWN (0% deep).
        val epochs = (0 until 15).map { i ->
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = start + i * 30_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.0005f,
                movementVariability = 0.0001f
            )
        }
        database.sleepEpochDao().insertAll(epochs)

        val vm = newViewModel()
        var stopped = false
        vm.stopTracking(context, onStopped = { stopped = true })
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && !stopped) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertThat(stopped).isTrue()
        val completed = sleepRepository.getSession(sessionId)!!
        assertThat(completed.isCompleted).isTrue()
        assertThat(completed.deepSleepPercent).isEqualTo(0f)
        assertThat(Shadows.shadowOf(notificationManager).getNotification(1004)).isNull()
    }

    @Test
    fun estimatedNightWithLowDeepSleep_firesDeepSleepAlert() = runBlocking {
        val now = System.currentTimeMillis()
        val start = now - 6 * 3600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        // Varied movement (non-flat) so stages are estimated (LIGHT/REM), with < 10% DEEP.
        val epochs = (0 until 20).map { i ->
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = start + i * 30_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = if (i % 3 == 0) 0.02f else if (i % 3 == 1) 0.05f else 0.09f,
                movementVariability = if (i % 2 == 0) 0.01f else 0.04f
            )
        }
        database.sleepEpochDao().insertAll(epochs)

        val vm = newViewModel()
        var stopped = false
        vm.stopTracking(context, onStopped = { stopped = true })
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && !stopped) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertThat(stopped).isTrue()
        val completed = sleepRepository.getSession(sessionId)!!
        assertThat(completed.isCompleted).isTrue()
        assertThat(completed.deepSleepPercent + completed.lightSleepPercent + completed.remSleepPercent).isGreaterThan(0f)
        assertThat(completed.deepSleepPercent).isLessThan(10f)
        assertThat(Shadows.shadowOf(notificationManager).getNotification(1004)).isNotNull()
    }

    @Test
    fun loadSessionDetail_forFlatNight_neverNamesEfficiencyOrDeepSleep() = runBlocking {
        val now = System.currentTimeMillis()
        val start = now - 8 * 3600_000L
        val flatId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = now,
                sleepDurationMinutes = 240,
                timeInBedMinutes = 240,
                sleepEfficiency = 100f,
                deepSleepPercent = 0f,
                lightSleepPercent = 0f,
                remSleepPercent = 0f,
                wakeEvents = 0,
                sleepScore = 70,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        database.sleepEpochDao().insertAll(
            (0 until 12).map { i ->
                SleepEpochEntity(
                    sessionId = flatId,
                    timestampMillis = start + i * 30_000L,
                    stage = SleepStage.UNKNOWN.name,
                    movementMagnitude = 0.0005f
                )
            }
        )

        val vm = newViewModel()
        vm.loadSessionDetail(flatId)
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (vm.lastScore.value != null) break
            Thread.sleep(20)
        }

        val score = vm.lastScore.value!!
        assertThat(score.explanation.lowercase()).doesNotContain("efficiency")
        assertThat(score.explanation.lowercase()).doesNotContain("deep sleep")
        assertThat(score.russianExplanation.lowercase()).doesNotContain("эффективность")
        assertThat(score.russianExplanation.lowercase()).doesNotContain("глубокий сон")
    }

    @Test
    fun morningReviewHomeAndSessionDetail_useSessionDisplayMetrics() {
        val root = repoRoot()
        val morning = File(root, "feature/tracking/src/main/java/dev/vic41148/somn/feature/tracking/ui/MorningReviewScreen.kt").readText()
        val home = File(root, "feature/tracking/src/main/java/dev/vic41148/somn/feature/tracking/ui/HomeScreen.kt").readText()
        val detail = File(root, "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/SessionDetailScreen.kt").readText()

        assertThat(morning).contains("sessionDisplayMetrics(")
        assertThat(morning).contains("metrics.efficiencyText")
        assertThat(morning).contains("metrics.deepText")

        assertThat(home).contains("sessionDisplayMetrics(")
        assertThat(home).contains("metrics.efficiencyText")
        assertThat(home).contains("metrics.deepText")

        assertThat(detail).contains("sessionDisplayMetrics(")
        assertThat(detail).contains("metrics.efficiencyText")
        assertThat(detail).contains("metrics.deepText")
        assertThat(detail).contains("metrics.remText")
        assertThat(detail).contains("metrics.lightText")
    }
}
