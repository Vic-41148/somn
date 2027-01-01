package dev.vic41148.somn.feature.tracking

import android.content.Context
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.AudioEventEntity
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
 * Verifies #210 Home card streams on [SleepTrackingViewModel]: `lastSessionEpochs`,
 * `lastSessionAudioCount`, and Home card visibility toggles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class HomeLastNightAndTogglesTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var preferences: SomnPreferencesRepository

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        runBlocking { preferences.clearAll() }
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
        runBlocking { preferences.clearAll() }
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

    @Test
    fun `lastSessionEpochs and lastSessionAudioCount track latest completed main session`() = runBlocking {
        val now = System.currentTimeMillis()
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 8 * 3600_000L,
                endTimeMillis = now - 3600_000L,
                sleepDurationMinutes = 420,
                sleepScore = 82,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = now - 7 * 3600_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.02f
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = now - 6 * 3600_000L,
                stage = SleepStage.DEEP.name,
                movementMagnitude = 0.005f
            )
        )
        database.audioEventDao().insert(
            AudioEventEntity(
                sessionId = sessionId,
                timestampMillis = now - 5 * 3600_000L,
                durationSeconds = 3,
                type = "SNORE",
                intensityDecibels = 58
            )
        )
        // Non-notable rows must be ignored by lastSessionAudioCount.
        database.audioEventDao().insert(
            AudioEventEntity(
                sessionId = sessionId,
                timestampMillis = now - 4 * 3600_000L,
                durationSeconds = 2,
                type = "AMBIENT",
                intensityDecibels = 40,
                excludedFromStats = true
            )
        )
        database.audioEventDao().insert(
            AudioEventEntity(
                sessionId = sessionId,
                timestampMillis = now - 3 * 3600_000L,
                durationSeconds = 2,
                type = "COUGH",
                intensityDecibels = 52,
                excludedFromStats = true
            )
        )
        database.audioEventDao().insert(
            AudioEventEntity(
                sessionId = sessionId,
                timestampMillis = now - 2 * 3600_000L,
                durationSeconds = 2,
                type = "MOVEMENT",
                intensityDecibels = 45,
                excludedFromStats = false
            )
        )

        val vm = newViewModel()
        val epochsSub = launch { vm.lastSessionEpochs.collect {} }
        val audioSub = launch { vm.lastSessionAudioCount.collect {} }
        repeat(15) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }

        assertThat(vm.lastSessionEpochs.value.map { it.stage })
            .containsExactly(SleepStage.LIGHT, SleepStage.DEEP)
            .inOrder()
        assertThat(vm.lastSessionAudioCount.value).isEqualTo(1)
        epochsSub.cancel()
        audioSub.cancel()
    }

    @Test
    fun `deleting latest main sleep immediately updates lastSession, epochs, audioCount, and score`() = runBlocking {
        val now = System.currentTimeMillis()
        val olderId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 32 * 3600_000L,
                endTimeMillis = now - 24 * 3600_000L,
                sleepDurationMinutes = 450,
                timeInBedMinutes = 480,
                sleepEfficiency = 93.75f,
                deepSleepPercent = 20f,
                remSleepPercent = 22f,
                sleepScore = 80,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = olderId,
                timestampMillis = now - 31 * 3600_000L,
                stage = SleepStage.DEEP.name,
                movementMagnitude = 0.005f
            )
        )
        val latestId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 8 * 3600_000L,
                endTimeMillis = now - 3600_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                sleepEfficiency = 100f,
                deepSleepPercent = 18f,
                remSleepPercent = 20f,
                sleepScore = 85,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = latestId,
                timestampMillis = now - 7 * 3600_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.02f
            )
        )
        database.audioEventDao().insert(
            AudioEventEntity(
                sessionId = latestId,
                timestampMillis = now - 5 * 3600_000L,
                durationSeconds = 3,
                type = "SNORE",
                intensityDecibels = 58
            )
        )

        val vm = newViewModel()
        val epochsSub = launch { vm.lastSessionEpochs.collect {} }
        val audioSub = launch { vm.lastSessionAudioCount.collect {} }
        repeat(20) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        assertThat(vm.lastSession.value?.id).isEqualTo(latestId)
        assertThat(vm.lastSessionAudioCount.value).isEqualTo(1)
        assertThat(vm.lastScore.value).isNotNull()

        val latestDomain = sleepRepository.getSession(latestId)!!
        sleepRepository.deleteSession(latestDomain)
        repeat(25) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        assertThat(vm.lastSession.value?.id).isEqualTo(olderId)
        assertThat(vm.lastSessionEpochs.value.map { it.stage }).containsExactly(SleepStage.DEEP)
        assertThat(vm.lastSessionAudioCount.value).isEqualTo(0)
        assertThat(vm.lastScore.value).isNotNull()

        val olderDomain = sleepRepository.getSession(olderId)!!
        sleepRepository.deleteSession(olderDomain)
        repeat(25) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        assertThat(vm.lastSession.value).isNull()
        assertThat(vm.lastSessionEpochs.value).isEmpty()
        assertThat(vm.lastSessionAudioCount.value).isEqualTo(0)
        assertThat(vm.lastScore.value).isNull()
        epochsSub.cancel()
        audioSub.cancel()
    }

    @Test
    fun `home card visibility flows mirror preference updates`() = runBlocking {
        val vm = newViewModel()
        val jobs = listOf(
            launch { vm.showHomeThisWeek.collect {} },
            launch { vm.showHomeWeeklyRhythm.collect {} },
            launch { vm.showHomeSleepDebt.collect {} },
            launch { vm.showHomeWindDown.collect {} },
            launch { vm.showHomeSmartAlarm.collect {} },
            launch { vm.showHomeDiary.collect {} }
        )

        preferences.updateShowHomeThisWeek(false)
        preferences.updateShowHomeWeeklyRhythm(false)
        preferences.updateShowHomeSmartAlarm(false)
        preferences.updateShowHomeDiary(false)
        repeat(15) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }

        assertThat(vm.showHomeThisWeek.first()).isFalse()
        assertThat(vm.showHomeWeeklyRhythm.first()).isFalse()
        assertThat(vm.showHomeSleepDebt.first()).isTrue()
        assertThat(vm.showHomeWindDown.first()).isTrue()
        assertThat(vm.showHomeSmartAlarm.first()).isFalse()
        assertThat(vm.showHomeDiary.first()).isFalse()
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `rhythm bars wear score color only for scored sensor nights`() {
        fun session(type: SessionType, score: Int) = dev.vic41148.somn.core.domain.model.SleepSession(
            startTimeMillis = 1_767_841_200_000L,
            endTimeMillis = 1_767_841_200_000L + 420 * 60_000L,
            sleepDurationMinutes = 420,
            sleepScore = score,
            isCompleted = true,
            sessionType = type
        )

        assertThat(
            dev.vic41148.somn.feature.tracking.ui.rhythmBarUsesScoreColor(
                session(SessionType.MAIN_SLEEP, 85), showScores = true
            )
        ).isTrue()
        assertThat(
            dev.vic41148.somn.feature.tracking.ui.rhythmBarUsesScoreColor(
                session(SessionType.SHIFT, 85), showScores = true
            )
        ).isTrue()
        // Diary scores are synthetic and 0 means unscored: neutral color either way.
        assertThat(
            dev.vic41148.somn.feature.tracking.ui.rhythmBarUsesScoreColor(
                session(SessionType.DIARY, 85), showScores = true
            )
        ).isFalse()
        assertThat(
            dev.vic41148.somn.feature.tracking.ui.rhythmBarUsesScoreColor(
                session(SessionType.MAIN_SLEEP, 0), showScores = true
            )
        ).isFalse()
        assertThat(
            dev.vic41148.somn.feature.tracking.ui.rhythmBarUsesScoreColor(
                session(SessionType.NAP, 85), showScores = true
            )
        ).isFalse()
        assertThat(
            dev.vic41148.somn.feature.tracking.ui.rhythmBarUsesScoreColor(
                session(SessionType.MAIN_SLEEP, 85), showScores = false
            )
        ).isFalse()
    }
}
