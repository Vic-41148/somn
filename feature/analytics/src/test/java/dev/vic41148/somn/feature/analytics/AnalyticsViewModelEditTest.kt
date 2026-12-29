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
                movementMagnitude = 0.01f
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
        assertThat(updated.sleepScore).isEqualTo(93)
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
}
