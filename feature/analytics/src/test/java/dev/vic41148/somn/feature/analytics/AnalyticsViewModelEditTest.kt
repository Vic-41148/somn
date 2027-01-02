package dev.vic41148.somn.feature.analytics

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.database.entity.UserProfileEntity
import dev.vic41148.somn.core.data.repository.ExistingSleepWindow
import dev.vic41148.somn.core.data.repository.HealthConnectGateway
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.PreparedSleepRecord
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.TagRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.EPOCH_DURATION_MS
import dev.vic41148.somn.core.domain.usecase.EditSessionTimeError
import dev.vic41148.somn.core.domain.usecase.ExportCsvUseCase
import dev.vic41148.somn.core.domain.usecase.ManualSessionUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AnalyticsViewModelEditTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var sleepRepository: SleepRepository
    private lateinit var userProfileRepository: UserProfileRepository
    private lateinit var viewModel: AnalyticsViewModel
    private lateinit var fakeGateway: RecordingHealthConnectGateway

    private class RecordingHealthConnectGateway : HealthConnectGateway {
        val insertedRecords = mutableListOf<PreparedSleepRecord>()
        override suspend fun isAuthorized(): Boolean = true
        override suspend fun syncVitals(sessionId: Long, startMillis: Long, endMillis: Long) = Unit
        override suspend fun readSleepWindows(startMillis: Long, endMillis: Long): List<ExistingSleepWindow> =
            emptyList()
        override suspend fun insertSleepRecord(record: PreparedSleepRecord): String {
            insertedRecords += record
            return "new-hc-record-${insertedRecords.size}"
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        preferences = SomnPreferencesRepository(context, encryption)
        runBlocking {
            preferences.clearAll()
            preferences.updateHealthConnectEnabled(true)
            preferences.setHealthConnectSyncSinceMillis(0L)
        }
        sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        userProfileRepository = UserProfileRepository(database.userProfileDao())
        val hcManager = HealthConnectManager(context)
        val hcRepo = HealthConnectRepository(hcManager, sleepRepository)
        fakeGateway = RecordingHealthConnectGateway()
        viewModel = AnalyticsViewModel(
            sleepRepository = sleepRepository,
            tagRepository = TagRepository(database.tagDao()),
            exportCsv = ExportCsvUseCase(),
            audioClipStore = AudioClipStore(context, encryption),
            preferencesRepository = preferences,
            manualSessionUseCase = ManualSessionUseCase(),
            userProfileRepository = userProfileRepository,
            calculateSleepScoreUseCase = CalculateSleepScoreUseCase(),
            healthConnectSync = HealthConnectSync.createForTesting(
                gateway = fakeGateway,
                sleepRepository = sleepRepository,
                preferencesRepository = preferences
            ),
            healthConnectRepository = hcRepo
        )
    }

    @After
    fun tearDown() {
        runBlocking { preferences.clearAll() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun editSessionTimes_trimsEpochsRecomputesScoreMarksEditedAndClearsStaleHcId() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true))

        val now = System.currentTimeMillis()
        val start = now - 9 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                sleepEfficiency = 100f,
                deepSleepPercent = 20f,
                lightSleepPercent = 80f,
                sleepScore = 90,
                isCompleted = true,
                healthConnectRecordId = "old-hc-record"
            )
        )
        val newStart = start + 600_000L
        val newEnd = end - 1 * 3_600_000L
        val epochEntities = mutableListOf<SleepEpochEntity>()
        var t = start
        var idx = 0
        while (t < end) {
            val stage = when {
                t < newStart -> SleepStage.AWAKE
                t >= newEnd -> SleepStage.AWAKE
                idx % 4 == 0 -> SleepStage.DEEP
                else -> SleepStage.LIGHT
            }
            epochEntities += SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = t,
                stage = stage.name,
                movementMagnitude = if (idx % 2 == 0) 0.005f else 0.04f,
                movementVariability = if (idx % 2 == 0) 0.002f else 0.02f
            )
            t += EPOCH_DURATION_MS
            idx++
        }
        database.sleepEpochDao().insertAll(epochEntities)

        val err = viewModel.editSessionTimes(sessionId, newStart, newEnd)
        assertThat(err).isNull()

        val updated = sleepRepository.getSession(sessionId)!!
        assertThat(updated.startTimeMillis).isEqualTo(newStart)
        assertThat(updated.endTimeMillis).isEqualTo(newEnd)
        assertThat(updated.editedAtMillis).isNotNull()
        assertThat(updated.timeInBedMinutes).isEqualTo(410)
        assertThat(updated.sleepDurationMinutes).isEqualTo(410)
        // Thin history (< 3 primary nights) omits consistency -> renormalized over 80 = 96.
        assertThat(updated.sleepScore).isEqualTo(96)
        // Prior HC record ID triggers re-export through HealthConnectSync to replace the old window.
        assertThat(fakeGateway.insertedRecords).hasSize(1)
        assertThat(fakeGateway.insertedRecords.single().startMillis).isEqualTo(newStart)
        assertThat(fakeGateway.insertedRecords.single().endMillis).isEqualTo(newEnd)
        assertThat(updated.healthConnectRecordId).isEqualTo("new-hc-record-1")

        val remainingEpochs = sleepRepository.getEpochs(sessionId)
        assertThat(remainingEpochs).hasSize(820)
        assertThat(remainingEpochs.all { it.timestampMillis in newStart until newEnd }).isTrue()
    }

    @Test
    fun editSessionTimes_withoutPriorHealthConnectRecord_skipsHealthConnectResync() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true))
        val now = System.currentTimeMillis()
        val start = now - 9 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                isCompleted = true,
                healthConnectRecordId = null
            )
        )
        val err = viewModel.editSessionTimes(sessionId, start + 600_000L, end - 3_600_000L)
        assertThat(err).isNull()
        assertThat(fakeGateway.insertedRecords).isEmpty()
        assertThat(sleepRepository.getSession(sessionId)!!.healthConnectRecordId).isNull()
    }

    @Test
    fun editSessionTimes_rejectsInvalidRangeWithoutModifyingDatabase() = runBlocking {
        val now = System.currentTimeMillis()
        val id = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 8 * 3_600_000L,
                endTimeMillis = now - 1 * 3_600_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                isCompleted = true
            )
        )
        val err = viewModel.editSessionTimes(id, now - 3_600_000L, now + 3_600_000L)
        assertThat(err).isEqualTo(EditSessionTimeError.IN_FUTURE)
        assertThat(sleepRepository.getSession(id)!!.editedAtMillis).isNull()
    }

    @Test
    fun editSessionTimes_forDiarySession_preservesDiaryScoringAndMetadata() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true))
        val now = System.currentTimeMillis()
        val start = now - 8 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val diaryId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                sleepEfficiency = 100f,
                sleepOnsetMinutes = 15,
                wakeEvents = 2,
                moodRating = 4,
                sleepScore = 85,
                isCompleted = true,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY.name,
                timezoneId = "UTC"
            )
        )

        val newEnd = start + 6 * 3_600_000L // 360 min = 0.75 of 480 min target
        val err = viewModel.editSessionTimes(diaryId, start, newEnd)
        assertThat(err).isNull()

        val updated = sleepRepository.getSession(diaryId)!!
        val expectedDiaryScore = dev.vic41148.somn.core.domain.usecase.DiarySessionUseCase()
            .scoreForDuration(sleepMinutes = 360, subjectiveQuality = 4, targetMinutes = 480)
        assertThat(updated.sessionType).isEqualTo(dev.vic41148.somn.core.domain.model.SessionType.DIARY)
        assertThat(updated.sleepScore).isEqualTo(expectedDiaryScore)
        assertThat(updated.moodRating).isEqualTo(4)
        assertThat(updated.sleepOnsetMinutes).isEqualTo(15)
        assertThat(updated.wakeEvents).isEqualTo(2)
    }

    @Test
    fun updateMood_forDiarySession_recomputesStoredScore() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true))
        val now = System.currentTimeMillis()
        val start = now - 8 * 3_600_000L
        val diaryId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = start + 8 * 3_600_000L,
                sleepDurationMinutes = 445,
                timeInBedMinutes = 480,
                sleepEfficiency = 92f,
                sleepOnsetMinutes = 15,
                wakeEvents = 2,
                moodRating = 4,
                sleepScore = 85,
                isCompleted = true,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY.name,
                timezoneId = "UTC"
            )
        )

        viewModel.updateMood(diaryId, 1)

        val updated = sleepRepository.getSession(diaryId)!!
        val expected = dev.vic41148.somn.core.domain.usecase.DiarySessionUseCase()
            .scoreForDuration(sleepMinutes = 445, subjectiveQuality = 1, targetMinutes = 480)
        assertThat(updated.moodRating).isEqualTo(1)
        assertThat(updated.sleepScore).isEqualTo(expected)
    }

    @Test
    fun updateMood_forTrackedSession_keepsScore() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true))
        val now = System.currentTimeMillis()
        val start = now - 8 * 3_600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = start + 8 * 3_600_000L,
                sleepDurationMinutes = 460,
                timeInBedMinutes = 480,
                sleepScore = 77,
                moodRating = 3,
                isCompleted = true,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )

        viewModel.updateMood(sessionId, 5)

        val updated = sleepRepository.getSession(sessionId)!!
        assertThat(updated.moodRating).isEqualTo(5)
        assertThat(updated.sleepScore).isEqualTo(77)
    }

    @Test
    fun editSessionTimes_changingMainSleepToNap_clearsScoreAndOversleep() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 6.0f, onboardingCompleted = true))
        val now = System.currentTimeMillis()
        val start = now - 10 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 540,
                timeInBedMinutes = 540,
                sleepEfficiency = 100f,
                sleepScore = 88,
                isOversleep = true,
                isCompleted = true,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )

        val err = viewModel.editSessionTimes(
            sessionId = sessionId,
            newStartMillis = start,
            newEndMillis = end,
            newSessionType = dev.vic41148.somn.core.domain.model.SessionType.NAP
        )
        assertThat(err).isNull()

        val updated = sleepRepository.getSession(sessionId)!!
        assertThat(updated.sessionType).isEqualTo(dev.vic41148.somn.core.domain.model.SessionType.NAP)
        assertThat(updated.sleepScore).isEqualTo(0)
        assertThat(updated.isOversleep).isFalse()
        assertThat(updated.editedAtMillis).isNotNull()
    }

    @Test
    fun editSessionTimes_changingMainSleepToShift_recomputesWithShiftRules() = runBlocking {
        val profile = UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true)
        database.userProfileDao().upsert(profile)
        val now = System.currentTimeMillis()
        val start = now - 9 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                sleepEfficiency = 90f,
                deepSleepPercent = 20f,
                lightSleepPercent = 60f,
                remSleepPercent = 20f,
                sleepScore = 70,
                isCompleted = true,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        val epochEntities = mutableListOf<SleepEpochEntity>()
        var t = start
        var idx = 0
        while (t < end) {
            val stage = if (idx % 5 == 0) SleepStage.DEEP else SleepStage.LIGHT
            epochEntities += SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = t,
                stage = stage.name,
                movementMagnitude = if (idx % 2 == 0) 0.005f else 0.04f,
                movementVariability = if (idx % 2 == 0) 0.002f else 0.02f
            )
            t += EPOCH_DURATION_MS
            idx++
        }
        database.sleepEpochDao().insertAll(epochEntities)

        val err = viewModel.editSessionTimes(
            sessionId = sessionId,
            newStartMillis = start,
            newEndMillis = end,
            newSessionType = dev.vic41148.somn.core.domain.model.SessionType.SHIFT
        )
        assertThat(err).isNull()

        val updated = sleepRepository.getSession(sessionId)!!
        assertThat(updated.sessionType).isEqualTo(dev.vic41148.somn.core.domain.model.SessionType.SHIFT)
        assertThat(updated.editedAtMillis).isNotNull()
        val expectedScore = CalculateSleepScoreUseCase().scoreForSession(
            session = updated,
            profile = userProfileRepository.getProfile(),
            efficiencyAndStagesEstimated = true
        )
        assertThat(updated.sleepScore).isEqualTo(expectedScore)
    }

    @Test
    fun editSessionTimes_forDiarySession_ignoresRequestedTypeChange() = runBlocking {
        database.userProfileDao().upsert(UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true))
        val now = System.currentTimeMillis()
        val start = now - 8 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val diaryId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                moodRating = 3,
                sleepScore = 75,
                isCompleted = true,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY.name,
                timezoneId = "UTC"
            )
        )

        val err = viewModel.editSessionTimes(
            sessionId = diaryId,
            newStartMillis = start,
            newEndMillis = end,
            newSessionType = dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP
        )
        assertThat(err).isNull()

        val updated = sleepRepository.getSession(diaryId)!!
        assertThat(updated.sessionType).isEqualTo(dev.vic41148.somn.core.domain.model.SessionType.DIARY)
    }
}
