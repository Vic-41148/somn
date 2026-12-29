package dev.vic41148.somn.feature.analytics

import android.content.Context
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.UserProfileEntity
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ManualSessionUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * Regression test for F-13: saving a manual sleep session must score it (using user profile
 * targets when available) and record the device timezone instead of 0 / UTC.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualSessionViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var userProfileRepository: UserProfileRepository
    private lateinit var viewModel: ManualSessionViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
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
        userProfileRepository = UserProfileRepository(database.userProfileDao())
        viewModel = ManualSessionViewModel(
            manualSessionUseCase = ManualSessionUseCase(),
            sleepRepository = sleepRepository,
            preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils()),
            userProfileRepository = userProfileRepository,
            calculateSleepScoreUseCase = CalculateSleepScoreUseCase()
        )
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun save_persistsScoredSessionWithDeviceTimezone() = runBlocking {
        database.userProfileDao().upsert(
            UserProfileEntity(targetSleepHours = 7.5f, onboardingCompleted = true)
        )
        val start = 1_753_900_000_000L
        val end = start + 8 * 3_600_000L

        viewModel.save(start, end)
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
        while (!viewModel.saved.value && System.nanoTime() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.saved.value).isTrue()
        val stored = sleepRepository.observeCompletedSessions().first().single()
        assertThat(stored.sleepScore).isGreaterThan(0)
        assertThat(stored.timezoneId).isEqualTo(ZoneId.systemDefault().id)
    }

    @Test
    fun save_persistsExplicitSessionType() = runBlocking {
        val start = 1_753_900_000_000L
        val end = start + 2 * 3_600_000L

        viewModel.save(start, end, sessionType = SessionType.NAP)
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
        while (!viewModel.saved.value && System.nanoTime() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.saved.value).isTrue()
        val stored = sleepRepository.observeCompletedSessions().first().single()
        assertThat(stored.sessionType).isEqualTo(SessionType.NAP)
        assertThat(stored.sleepDurationMinutes).isEqualTo(120)
    }

    @Test
    fun save_eightHourManualNight_notPenalizedForZeroDeepSleep() = runBlocking {
        database.userProfileDao().upsert(
            UserProfileEntity(targetSleepHours = 8.0f, onboardingCompleted = true)
        )
        val start = 1_753_900_000_000L
        val end = start + 8 * 3_600_000L

        viewModel.save(start, end)
        val deadline = System.currentTimeMillis() + 3_000L
        while (!viewModel.saved.value && System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.advanceUntilIdle()
            Thread.sleep(20)
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.saved.value).isTrue()
        val stored = sleepRepository.observeCompletedSessions().first().single()
        assertThat(stored.deepSleepPercent).isEqualTo(0f)
        assertThat(stored.sleepScore).isAtLeast(90)
    }
}
