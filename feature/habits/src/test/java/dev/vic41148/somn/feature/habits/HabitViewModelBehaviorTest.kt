package dev.vic41148.somn.feature.habits

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.database.entity.TagEntity
import dev.vic41148.somn.core.data.database.entity.UserProfileEntity
import dev.vic41148.somn.core.data.repository.HabitLogRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.TagRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.CaffeineSource
import dev.vic41148.somn.core.domain.model.ExerciseIntensity
import dev.vic41148.somn.core.domain.model.ExerciseType
import dev.vic41148.somn.core.domain.model.HabitEntry
import dev.vic41148.somn.core.domain.usecase.CorrelationUseCase
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import kotlinx.coroutines.flow.first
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
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class HabitViewModelBehaviorTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var habitLogRepository: HabitLogRepository
    private lateinit var tagRepository: TagRepository
    private lateinit var viewModel: HabitViewModel

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        preferences.clearAll()
        database.userProfileDao().upsert(
            UserProfileEntity(onboardingCompleted = true, targetSleepHours = 8f)
        )
        habitLogRepository = HabitLogRepository(database.habitLogDao())
        tagRepository = TagRepository(database.tagDao())
        val sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        viewModel = HabitViewModel(
            appContext = context,
            habitLogRepository = habitLogRepository,
            sleepRepository = sleepRepository,
            userProfileRepository = UserProfileRepository(database.userProfileDao()),
            tagRepository = tagRepository,
            sleepDebtUseCase = SleepDebtUseCase(),
            correlationUseCase = CorrelationUseCase(),
            preferencesRepository = preferences
        )
        awaitCondition { !viewModel.isLoading.value && viewModel.sleepDebt.value != null }
    }

    @After
    fun tearDown() {
        runBlocking { preferences.clearAll() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate() && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun emptyDatabase_startsWithZeroDebtNoLogsAndNoImpacts() = runBlocking {
        assertThat(viewModel.todayLogs.value).isEmpty()
        assertThat(viewModel.sleepDebt.value?.totalDebtMinutes).isEqualTo(0)
        assertThat(viewModel.tagImpacts.value).isEmpty()
        assertThat(viewModel.shiftFlags.value).isEmpty()
        assertThat(viewModel.caffeineOutlook.value).isNull()
        assertThat(habitLogRepository.getAllLogs().first()).isEmpty()
    }

    @Test
    fun logMultipleHabitTypesAndDelete_persistsAndRemovesExactRows() = runBlocking {
        val today = LocalDate.now()
        val collector = launch(kotlinx.coroutines.Dispatchers.Unconfined) { viewModel.todayLogs.collect {} }

        viewModel.logEntry(
            HabitEntry.Caffeine(mg = 150, timeOfDay = LocalTime.of(14, 0), source = CaffeineSource.COFFEE),
            date = today
        )
        viewModel.logEntry(
            HabitEntry.Alcohol(units = 2f, timeOfDay = LocalTime.of(20, 30)),
            date = today
        )
        viewModel.logEntry(
            HabitEntry.Exercise(
                type = ExerciseType.RUNNING,
                durationMinutes = 35,
                intensity = ExerciseIntensity.VIGOROUS,
                timeOfDay = LocalTime.of(18, 0)
            ),
            date = today
        )
        awaitCondition { viewModel.todayLogs.value.size == 3 }

        val stored = habitLogRepository.getLogsForDate(today).first()
        assertThat(stored).hasSize(3)
        assertThat(stored.map { it.entry::class }).containsExactly(
            HabitEntry.Caffeine::class,
            HabitEntry.Alcohol::class,
            HabitEntry.Exercise::class
        )

        val caffeineRow = stored.first { it.entry is HabitEntry.Caffeine }
        viewModel.deleteLog(caffeineRow)
        awaitCondition { viewModel.todayLogs.value.size == 2 }

        assertThat(habitLogRepository.getLogsForDate(today).first().map { it.entry::class })
            .containsExactly(HabitEntry.Alcohol::class, HabitEntry.Exercise::class)
        collector.cancel()
    }

    @Test
    fun refreshDate_rollsOverTodayLogsCleanlyAcrossMidnight() = runBlocking {
        val day1 = LocalDate.now()
        val day2 = day1.plusDays(1)
        val collector = launch(kotlinx.coroutines.Dispatchers.Unconfined) { viewModel.todayLogs.collect {} }

        viewModel.logEntry(HabitEntry.Stress(level = 4), date = day1)
        awaitCondition { viewModel.todayLogs.value.size == 1 }
        assertThat(viewModel.todayLogs.value.single().date).isEqualTo(day1)

        viewModel.refreshDate(day2)
        awaitCondition { viewModel.todayLogs.value.isEmpty() }
        assertThat(viewModel.todayLogs.value).isEmpty()

        viewModel.logEntry(HabitEntry.Stress(level = 2), date = day2)
        awaitCondition { viewModel.todayLogs.value.size == 1 }
        assertThat(viewModel.todayLogs.value.single().date).isEqualTo(day2)
        assertThat((viewModel.todayLogs.value.single().entry as HabitEntry.Stress).level).isEqualTo(2)

        assertThat(habitLogRepository.getLogsForDate(day1).first()).hasSize(1)
        assertThat(habitLogRepository.getLogsForDate(day2).first()).hasSize(1)
        collector.cancel()
    }

    @Test
    fun sleepDebtAndTagImpacts_matchExactComputedValues() = runBlocking {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)

        // 14 consecutive nights at 420m vs 480m target (60m shortfall each):
        // decay-weighted (4-day half-life) = 60 * sum(0.5^(d/4) for d in 0..13) = 344m.
        // Tag first 6 nights (score 60) with "Travel", remaining 8 nights (score 80) untagged -> -20 pts diff.
        val travelTagId = database.tagDao().insert(
            TagEntity(name = "Travel", category = "Context", icon = "flight")
        )
        for (daysAgo in 0..13) {
            val wakeDate = today.minusDays(daysAgo.toLong())
            val start = wakeDate.minusDays(1).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
            val end = wakeDate.atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
            val tagged = daysAgo < 6
            val id = database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = start,
                    endTimeMillis = end,
                    timezoneId = zone.id,
                    timeInBedMinutes = 420,
                    sleepDurationMinutes = 420,
                    sleepScore = if (tagged) 60 else 80,
                    isCompleted = true
                )
            )
            if (tagged) {
                tagRepository.addTagToSession(id, travelTagId)
            }
        }

        awaitCondition {
            viewModel.sleepDebt.value?.totalDebtMinutes == 344 &&
                viewModel.tagImpacts.value.any { it.tagName == "Travel" }
        }

        assertThat(viewModel.sleepDebt.value?.totalDebtMinutes).isEqualTo(344)
        assertThat(viewModel.recoveryPlan.value?.estimatedRecoveryDays).isEqualTo(4)
        // Monotonic capped recovery pace (MAX_ADDITIONAL_PER_NIGHT = 90).
        assertThat(viewModel.recoveryPlan.value?.additionalMinutesPerNight).isEqualTo(90)

        val impact = viewModel.tagImpacts.value.single { it.tagName == "Travel" }
        assertThat(impact.taggedAvgScore).isEqualTo(60)
        assertThat(impact.untaggedAvgScore).isEqualTo(80)
    }
}
