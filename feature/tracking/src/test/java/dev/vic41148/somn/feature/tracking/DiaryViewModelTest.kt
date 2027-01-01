package dev.vic41148.somn.feature.tracking

import android.content.Context
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.DiarySessionUseCase
import dev.vic41148.somn.core.domain.usecase.DiaryValidationError
import dev.vic41148.somn.core.domain.usecase.PostpartumFragmentationUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import dev.vic41148.somn.core.notifications.DeepSleepAlertNotifier
import dev.vic41148.somn.core.notifications.HormonalPhaseNotifier
import dev.vic41148.somn.core.notifications.NotificationEngine
import dev.vic41148.somn.core.notifications.PPDRiskNotifier
import kotlinx.coroutines.flow.first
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
 * 4.8 (#40): diary start/stop timestamps live in DataStore (no service, no
 * sensors), so a started diary entry survives ViewModel/process recreation
 * until the morning form saves it as a completed DIARY session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class DiaryViewModelTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var userProfileRepository: UserProfileRepository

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
        userProfileRepository = UserProfileRepository(database.userProfileDao())
        runBlocking { preferences.clearAll() }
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
            userProfileRepository = userProfileRepository,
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

    @Test
    fun diaryStartSurvivesViewModelRecreationUntilSaved() {
        val startMillis = 1_767_841_200_000L
        val viewModel = newViewModel()

        viewModel.startDiaryEntry(startMillis)
        assertThat(pumpUntil(5_000) { viewModel.diaryStartMillis.value == startMillis }).isTrue()

        // A fresh ViewModel (process death equivalent) still sees the open entry.
        val recreated = newViewModel()
        assertThat(
            pumpUntil(5_000) { recreated.diaryStartMillis.value == startMillis }
        ).isTrue()

        val stopMillis = startMillis + 8 * 60 * 60 * 1000L
        recreated.stopDiaryEntry(stopMillis)
        assertThat(
            pumpUntil(5_000) { recreated.diaryPendingStopMillis.value == stopMillis }
        ).isTrue()
        // Pending stop is persisted: a recreated ViewModel (process death between
        // Stop and Save) restores the morning form with the original stop time.
        val recreatedAfterStop = newViewModel()
        assertThat(
            pumpUntil(5_000) { recreatedAfterStop.diaryPendingStopMillis.value == stopMillis }
        ).isTrue()

        var saveDone = false
        var saveError: DiaryValidationError? = DiaryValidationError.ALREADY_SAVING
        recreated.saveDiaryEntry(
            latencyMinutes = 15,
            awakenings = 2,
            wasoMinutes = 20,
            subjectiveQuality = 4
        ) {
            saveError = it
            saveDone = true
        }
        assertThat(pumpUntil(5_000) { saveDone }).isTrue()
        assertThat(saveError).isNull()

        runBlocking {
            val sessions = sleepRepository.getAllCompletedSessions()
            assertThat(sessions).hasSize(1)
            assertThat(sessions.single().sessionType).isEqualTo(SessionType.DIARY)
            assertThat(sessions.single().sleepDurationMinutes).isEqualTo(445)
            assertThat(preferences.diaryStartMillis.first()).isNull()
            assertThat(preferences.diaryPendingStopMillis.first()).isNull()
        }
        Unit
    }

    @Test
    fun cancelDiaryEntryClearsPersistedStartAndPendingStop() {
        val startMillis = 1_767_841_200_000L
        val stopMillis = startMillis + 8 * 60 * 60 * 1000L
        val viewModel = newViewModel()

        viewModel.startDiaryEntry(startMillis)
        pumpUntil(5_000) { viewModel.diaryStartMillis.value == startMillis }
        viewModel.stopDiaryEntry(stopMillis)
        pumpUntil(5_000) { viewModel.diaryPendingStopMillis.value == stopMillis }

        viewModel.cancelDiaryEntry()
        assertThat(
            pumpUntil(5_000) {
                viewModel.diaryStartMillis.value == null &&
                    viewModel.diaryPendingStopMillis.value == null
            }
        ).isTrue()

        val recreated = newViewModel()
        assertThat(
            pumpUntil(5_000) {
                recreated.diaryStartMillis.value == null &&
                    recreated.diaryPendingStopMillis.value == null
            }
        ).isTrue()
        runBlocking {
            assertThat(preferences.diaryStartMillis.first()).isNull()
            assertThat(preferences.diaryPendingStopMillis.first()).isNull()
            assertThat(sleepRepository.getAllCompletedSessions()).isEmpty()
        }
        Unit
    }

    @Test
    fun invalidMorningFormKeepsEntryOpen() {
        val startMillis = 1_767_841_200_000L
        val viewModel = newViewModel()
        viewModel.startDiaryEntry(startMillis)
        pumpUntil(5_000) { viewModel.diaryStartMillis.value == startMillis }
        viewModel.stopDiaryEntry(startMillis + 30 * 60_000L)
        pumpUntil(5_000) { viewModel.diaryPendingStopMillis.value != null }

        var saveDone = false
        var saveError: DiaryValidationError? = null
        viewModel.saveDiaryEntry(
            latencyMinutes = 25,
            awakenings = 0,
            wasoMinutes = 10,
            subjectiveQuality = 3
        ) {
            saveError = it
            saveDone = true
        }
        pumpUntil(5_000) { saveDone }

        assertThat(saveError).isEqualTo(DiaryValidationError.LATENCY_WASO_EXCEEDS_BLOCK)
        runBlocking {
            assertThat(sleepRepository.getAllCompletedSessions()).isEmpty()
            assertThat(preferences.diaryStartMillis.first()).isEqualTo(startMillis)
        }
        Unit
    }

    @Test
    fun startTrackingBlockedWhileDiaryEntryOpen() {
        val startMillis = 1_767_841_200_000L
        runBlocking { preferences.setDiaryStartMillis(startMillis) }
        val viewModel = newViewModel()

        viewModel.startTracking(context)
        pumpUntil(2_000) { false }

        runBlocking {
            assertThat(sleepRepository.getActiveSession()).isNull()
            preferences.clearDiaryBlock()
        }
        Unit
    }

    @Test
    fun startTrackingBlockedWhileDiaryPendingStop() {
        val startMillis = 1_767_841_200_000L
        runBlocking {
            preferences.setDiaryStartMillis(startMillis)
            preferences.setDiaryPendingStopMillis(startMillis + 8 * 60 * 60 * 1000L)
        }
        val viewModel = newViewModel()

        viewModel.startTracking(context)
        pumpUntil(2_000) { false }

        runBlocking {
            assertThat(sleepRepository.getActiveSession()).isNull()
            preferences.clearDiaryBlock()
        }
        Unit
    }

    @Test
    fun doubleTapSaveDiaryEntryInsertsExactlyOneRow() {
        val startMillis = 1_767_841_200_000L
        val viewModel = newViewModel()
        viewModel.startDiaryEntry(startMillis)
        pumpUntil(5_000) { viewModel.diaryStartMillis.value == startMillis }
        viewModel.stopDiaryEntry(startMillis + 8 * 60 * 60 * 1000L)
        pumpUntil(5_000) { viewModel.diaryPendingStopMillis.value != null }

        val results = mutableListOf<DiaryValidationError?>()
        viewModel.saveDiaryEntry(
            latencyMinutes = 15,
            awakenings = 2,
            wasoMinutes = 20,
            subjectiveQuality = 4
        ) { results.add(it) }
        viewModel.saveDiaryEntry(
            latencyMinutes = 15,
            awakenings = 2,
            wasoMinutes = 20,
            subjectiveQuality = 4
        ) { results.add(it) }
        pumpUntil(5_000) { results.size == 2 }

        assertThat(results.count { it == null }).isEqualTo(1)
        runBlocking {
            assertThat(sleepRepository.getAllCompletedSessions()).hasSize(1)
        }
        Unit
    }

    @Test
    fun coldStartStartDiaryEntryDoesNotOverwritePersistedBlock() {
        val persistedStart = 1_767_841_200_000L
        val persistedStop = persistedStart + 8 * 60 * 60 * 1000L
        runBlocking {
            preferences.setDiaryStartMillis(persistedStart)
            preferences.setDiaryPendingStopMillis(persistedStop)
        }
        // Fresh ViewModel: mirrors still hold their null initial values.
        val viewModel = newViewModel()

        viewModel.startDiaryEntry(persistedStart + 60_000L)
        pumpUntil(2_000) { false }

        runBlocking {
            assertThat(preferences.diaryStartMillis.first()).isEqualTo(persistedStart)
            assertThat(preferences.diaryPendingStopMillis.first()).isEqualTo(persistedStop)
            preferences.clearDiaryBlock()
        }
        Unit
    }

    @Test
    fun coldStartStartDiaryEntryBailsWhenPendingStopPersisted() {
        val persistedStop = 1_767_841_200_000L
        runBlocking { preferences.setDiaryPendingStopMillis(persistedStop) }
        val viewModel = newViewModel()

        viewModel.startDiaryEntry(persistedStop - 8 * 60 * 60 * 1000L)
        pumpUntil(2_000) { false }

        runBlocking {
            assertThat(preferences.diaryStartMillis.first()).isNull()
            assertThat(preferences.diaryPendingStopMillis.first()).isEqualTo(persistedStop)
            preferences.clearDiaryBlock()
        }
        Unit
    }

    @Test
    fun diaryInsertLeavesHealthConnectSyncUnstamped() {
        val startMillis = 1_767_841_200_000L
        val viewModel = newViewModel()
        viewModel.startDiaryEntry(startMillis)
        pumpUntil(5_000) { viewModel.diaryStartMillis.value == startMillis }
        viewModel.stopDiaryEntry(startMillis + 8 * 60 * 60 * 1000L)
        pumpUntil(5_000) { viewModel.diaryPendingStopMillis.value != null }

        var saveDone = false
        viewModel.saveDiaryEntry(
            latencyMinutes = 15,
            awakenings = 2,
            wasoMinutes = 20,
            subjectiveQuality = 4
        ) { saveDone = true }
        assertThat(pumpUntil(5_000) { saveDone }).isTrue()

        runBlocking {
            val saved = sleepRepository.getAllCompletedSessions().single()
            // 0-epoch rows never upload: no PENDING state, no client record ID,
            // so deleting the night later creates no Health Connect tombstone.
            assertThat(saved.hcSyncState).isNull()
            assertThat(saved.healthConnectClientRecordId).isNull()
        }
        Unit
    }

    @Test
    fun moodEditOnDiarySessionRecomputesStoredScore() {
        val startMillis = 1_767_841_200_000L
        val viewModel = newViewModel()
        viewModel.startDiaryEntry(startMillis)
        pumpUntil(5_000) { viewModel.diaryStartMillis.value == startMillis }
        viewModel.stopDiaryEntry(startMillis + 8 * 60 * 60 * 1000L)
        pumpUntil(5_000) { viewModel.diaryPendingStopMillis.value != null }

        var saveDone = false
        viewModel.saveDiaryEntry(
            latencyMinutes = 15,
            awakenings = 2,
            wasoMinutes = 20,
            subjectiveQuality = 4
        ) { saveDone = true }
        assertThat(pumpUntil(5_000) { saveDone }).isTrue()

        val sessionId = runBlocking {
            sleepRepository.getAllCompletedSessions().single().id
        }
        val originalScore = runBlocking { sleepRepository.getSession(sessionId)!!.sleepScore }
        val expectedScore = DiarySessionUseCase().scoreForDuration(
            sleepMinutes = 445,
            subjectiveQuality = 1,
            targetMinutes = 480
        )
        assertThat(originalScore).isNotEqualTo(expectedScore)

        viewModel.updateMood(sessionId, 1)
        assertThat(
            pumpUntil(5_000) {
                runBlocking { sleepRepository.getSession(sessionId)?.moodRating } == 1
            }
        ).isTrue()
        runBlocking {
            val updated = sleepRepository.getSession(sessionId)!!
            assertThat(updated.moodRating).isEqualTo(1)
            assertThat(updated.sleepScore).isEqualTo(expectedScore)
        }
        Unit
    }
}
