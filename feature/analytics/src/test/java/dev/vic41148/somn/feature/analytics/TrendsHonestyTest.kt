package dev.vic41148.somn.feature.analytics

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
class TrendsHonestyTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var viewModel: TrendsViewModel

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        viewModel = TrendsViewModel(
            sleepRepository = sleepRepository,
            userProfileRepository = UserProfileRepository(database.userProfileDao()),
            preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils())
        )
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    private suspend fun drain() {
        repeat(15) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(15)
        }
    }

    @Test
    fun trends_skipsFlatTrackedNightForEfficiencyDeepAndRem_keepsNormalAndManual() = runBlocking {
        val now = System.currentTimeMillis()
        val flatId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 24 * 3600_000L,
                endTimeMillis = now - 16 * 3600_000L,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                sleepEfficiency = 100f,
                deepSleepPercent = 0f,
                lightSleepPercent = 0f,
                remSleepPercent = 0f,
                sleepScore = 75,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(sessionId = flatId, timestampMillis = now - 23 * 3600_000L, stage = SleepStage.UNKNOWN.name, movementMagnitude = 0.0005f)
        )

        val normalId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 48 * 3600_000L,
                endTimeMillis = now - 40 * 3600_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 500,
                sleepEfficiency = 84f,
                deepSleepPercent = 20f,
                lightSleepPercent = 58f,
                remSleepPercent = 22f,
                sleepScore = 82,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(sessionId = normalId, timestampMillis = now - 47 * 3600_000L, stage = SleepStage.DEEP.name, movementMagnitude = 0.01f)
        )

        val manualId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 72 * 3600_000L,
                endTimeMillis = now - 64 * 3600_000L,
                sleepDurationMinutes = 432,
                timeInBedMinutes = 480,
                sleepEfficiency = 90f,
                deepSleepPercent = 0f,
                lightSleepPercent = 0f,
                remSleepPercent = 0f,
                sleepScore = 70,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name
            )
        )

        val jobs = listOf(
            launch { viewModel.sessions.collect {} },
            launch { viewModel.rangedSessions.collect {} },
            launch { viewModel.sessionIdsWithEpochs.collect {} },
            launch { viewModel.metricSessions.collect {} },
            launch { viewModel.trendStats.collect {} }
        )
        drain()

        // EFFICIENCY skips flat (100%), keeps normal (84%) and manual (90%) -> avg 87%
        viewModel.selectMetric(TrendMetric.EFFICIENCY)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(normalId, manualId)
        assertThat(viewModel.trendStats.value!!.average).isEqualTo("87%")
        assertThat(viewModel.trendStats.value!!.nights).isEqualTo(2)

        // DEEP_PERCENT skips flat and manual, keeps normal (20%)
        viewModel.selectMetric(TrendMetric.DEEP_PERCENT)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(normalId)
        assertThat(viewModel.trendStats.value!!.average).isEqualTo("20%")

        // REM_PERCENT skips flat and manual, keeps normal (22%)
        viewModel.selectMetric(TrendMetric.REM_PERCENT)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(normalId)
        assertThat(viewModel.trendStats.value!!.average).isEqualTo("22%")

        // SCORE and DURATION still include flat night
        viewModel.selectMetric(TrendMetric.SCORE)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(flatId, normalId, manualId)

        viewModel.selectMetric(TrendMetric.DURATION_HOURS)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(flatId, normalId, manualId)

        jobs.forEach { it.cancel() }
    }

    @Test
    fun trends_onlyFlatTrackedNight_returnsEmptyForEfficiencyDeepAndRem() = runBlocking {
        val now = System.currentTimeMillis()
        val flatId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 24 * 3600_000L,
                endTimeMillis = now - 16 * 3600_000L,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                sleepEfficiency = 100f,
                deepSleepPercent = 0f,
                lightSleepPercent = 0f,
                remSleepPercent = 0f,
                sleepScore = 75,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(sessionId = flatId, timestampMillis = now - 23 * 3600_000L, stage = SleepStage.UNKNOWN.name, movementMagnitude = 0.0005f)
        )

        val jobs = listOf(
            launch { viewModel.sessions.collect {} },
            launch { viewModel.rangedSessions.collect {} },
            launch { viewModel.sessionIdsWithEpochs.collect {} },
            launch { viewModel.metricSessions.collect {} },
            launch { viewModel.trendStats.collect {} }
        )
        drain()

        for (metric in listOf(TrendMetric.EFFICIENCY, TrendMetric.DEEP_PERCENT, TrendMetric.REM_PERCENT)) {
            viewModel.selectMetric(metric)
            drain()
            assertThat(viewModel.metricSessions.value).isEmpty()
            assertThat(viewModel.trendStats.value).isNull()
        }

        jobs.forEach { it.cancel() }
    }

    @Test
    fun trends_rangedAllSessionsIncludesNapAndCommuteForEveningChart() = runBlocking {
        val now = System.currentTimeMillis()
        val mainId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 24 * 3600_000L,
                endTimeMillis = now - 16 * 3600_000L,
                sleepDurationMinutes = 480,
                sleepScore = 85,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name
            )
        )
        val napId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 10 * 3600_000L,
                endTimeMillis = now - 9 * 3600_000L,
                sleepDurationMinutes = 60,
                sleepScore = 0,
                isCompleted = true,
                sessionType = SessionType.NAP.name
            )
        )
        val commuteId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 6 * 3600_000L,
                endTimeMillis = now - 5 * 3600_000L,
                sleepDurationMinutes = 45,
                sleepScore = 0,
                isCompleted = true,
                sessionType = SessionType.COMMUTE.name
            )
        )

        val jobs = listOf(
            launch { viewModel.sessions.collect {} },
            launch { viewModel.allCompletedSessions.collect {} },
            launch { viewModel.rangedSessions.collect {} },
            launch { viewModel.rangedAllSessions.collect {} }
        )
        drain()

        assertThat(viewModel.rangedSessions.value.map { it.id }).containsExactly(mainId)
        assertThat(viewModel.rangedAllSessions.value.map { it.id }).containsExactly(mainId, napId, commuteId).inOrder()
        jobs.forEach { it.cancel() }
    }

    @Test
    fun trends_excludesDiarySyntheticScoreFromScoreMetric_keepsDuration() = runBlocking {
        val now = System.currentTimeMillis()
        val mainId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 48 * 3600_000L,
                endTimeMillis = now - 40 * 3600_000L,
                sleepDurationMinutes = 480,
                sleepScore = 88,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name
            )
        )
        val diaryId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 24 * 3600_000L,
                endTimeMillis = now - 16 * 3600_000L,
                sleepDurationMinutes = 450,
                sleepScore = 52,
                isCompleted = true,
                sessionType = SessionType.DIARY.name
            )
        )

        val jobs = listOf(
            launch { viewModel.sessions.collect {} },
            launch { viewModel.rangedSessions.collect {} },
            launch { viewModel.metricSessions.collect {} },
            launch { viewModel.trendStats.collect {} }
        )
        drain()

        viewModel.selectMetric(TrendMetric.SCORE)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(mainId)
        assertThat(viewModel.trendStats.value!!.average).isEqualTo("88")

        viewModel.selectMetric(TrendMetric.DURATION_HOURS)
        drain()
        assertThat(viewModel.metricSessions.value.map { it.id }).containsExactly(mainId, diaryId).inOrder()

        jobs.forEach { it.cancel() }
    }

    @Test
    fun trendsEfficiencyExcludesDiaryNightsAndDiaryOnlyHistoryIsEmpty() {
        val now = System.currentTimeMillis()
        fun night(id: Long, type: SessionType, efficiency: Float) = SleepSession(
            id = id,
            startTimeMillis = now - id * 24 * 3600_000L,
            endTimeMillis = now - id * 24 * 3600_000L + 8 * 3600_000L,
            sleepDurationMinutes = 450,
            timeInBedMinutes = 480,
            sleepEfficiency = efficiency,
            sleepScore = 70,
            isCompleted = true,
            sessionType = type
        )
        val tracked = night(1, SessionType.MAIN_SLEEP, 90f)
        val manual = night(2, SessionType.MAIN_SLEEP, 85f)
        val diary = night(3, SessionType.DIARY, 99f)

        val efficiencyNights = viewModel.sessionsForMetric(
            listOf(tracked, manual, diary), TrendMetric.EFFICIENCY, emptySet()
        )
        assertThat(efficiencyNights.map { it.id }).containsExactly(1L, 2L).inOrder()

        // Diary-only history: no honest efficiency (or score) nights at all, so
        // the screen renders its diary-specific empty state, never a 0% ring.
        assertThat(
            viewModel.sessionsForMetric(listOf(diary), TrendMetric.EFFICIENCY, emptySet())
        ).isEmpty()
        assertThat(
            viewModel.sessionsForMetric(listOf(diary), TrendMetric.SCORE, emptySet())
        ).isEmpty()
        // Duration still counts diary nights.
        assertThat(
            viewModel.sessionsForMetric(listOf(diary), TrendMetric.DURATION_HOURS, emptySet())
        ).containsExactly(diary)
    }
}
