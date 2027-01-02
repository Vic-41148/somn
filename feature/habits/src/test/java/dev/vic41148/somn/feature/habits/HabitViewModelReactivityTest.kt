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
import dev.vic41148.somn.core.domain.model.HabitEntry
import dev.vic41148.somn.core.domain.usecase.CorrelationUseCase
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.ZoneId
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class HabitViewModelReactivityTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var viewModel: HabitViewModel

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database.userProfileDao().upsert(UserProfileEntity(onboardingCompleted = true, targetSleepHours = 8f))
        val sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        viewModel = HabitViewModel(
            appContext = context,
            habitLogRepository = HabitLogRepository(database.habitLogDao()),
            sleepRepository = sleepRepository,
            userProfileRepository = UserProfileRepository(database.userProfileDao()),
            tagRepository = TagRepository(database.tagDao()),
            sleepDebtUseCase = SleepDebtUseCase(),
            correlationUseCase = CorrelationUseCase(),
            preferencesRepository = SomnPreferencesRepository(context, EncryptionUtils())
        )
        drainAsync()
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    private fun drainAsync() {
        repeat(6) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun sleepDebtAndTagImpactsReactToNewSessionsAndSessionTagChanges() = runBlocking {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault().id

        assertThat(viewModel.sleepDebt.value?.totalDebtMinutes ?: 0).isEqualTo(0)
        assertThat(viewModel.tagImpacts.value).isEmpty()

        // Insert 10 nights (5 short low-score, 5 longer higher-score) without recreating VM.
        val shortIds = (1..5).map { day ->
            val end = now - TimeUnit.DAYS.toMillis(day.toLong())
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = end - TimeUnit.HOURS.toMillis(5),
                    endTimeMillis = end,
                    timezoneId = zone,
                    timeInBedMinutes = 300,
                    sleepDurationMinutes = 300,
                    sleepScore = 60,
                    isCompleted = true
                )
            )
        }
        for (day in 6..10) {
            val end = now - TimeUnit.DAYS.toMillis(day.toLong())
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = end - TimeUnit.HOURS.toMillis(7),
                    endTimeMillis = end,
                    timezoneId = zone,
                    timeInBedMinutes = 420,
                    sleepDurationMinutes = 420,
                    sleepScore = 88,
                    isCompleted = true
                )
            )
        }
        drainAsync()
        assertThat(viewModel.sleepDebt.value?.totalDebtMinutes ?: 0).isGreaterThan(0)

        // Attach tag to 5 nights -> tagImpacts must recompute reactively when session_tags changes.
        val tagId = database.tagDao().insert(TagEntity(name = "Late caffeine", category = "Habits", icon = "coffee"))
        val tagRepo = TagRepository(database.tagDao())
        shortIds.forEach { sessionId -> tagRepo.addTagToSession(sessionId, tagId) }
        drainAsync()

        assertThat(viewModel.tagImpacts.value.map { it.tagName }).contains("Late caffeine")
    }

    @Test
    fun logEntry_emitsLoggedFeedbackAndClearToastResetsIt() = runBlocking {
        assertThat(viewModel.toastFeedback.value).isNull()
        viewModel.logEntry(HabitEntry.Stress(level = 2))
        drainAsync()

        assertThat(viewModel.toastFeedback.value).isEqualTo(HabitLogFeedback.LOGGED)

        viewModel.clearToast()
        assertThat(viewModel.toastFeedback.value).isNull()
    }

    @Test
    fun tagImpacts_excludesDiarySyntheticScores() = runBlocking {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault().id
        val tagId = database.tagDao().insert(TagEntity(name = "Reading", category = "Habits", icon = "book"))
        val tagRepo = TagRepository(database.tagDao())

        // 5 tagged DIARY nights + 5 untagged MAIN_SLEEP nights -> must NOT produce a tag impact.
        for (day in 1..5) {
            val end = now - TimeUnit.DAYS.toMillis(day.toLong())
            val id = database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = end - TimeUnit.HOURS.toMillis(7),
                    endTimeMillis = end,
                    timezoneId = zone,
                    timeInBedMinutes = 420,
                    sleepDurationMinutes = 420,
                    sleepScore = 40,
                    sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY.name,
                    isCompleted = true
                )
            )
            tagRepo.addTagToSession(id, tagId)
        }
        for (day in 6..10) {
            val end = now - TimeUnit.DAYS.toMillis(day.toLong())
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = end - TimeUnit.HOURS.toMillis(7),
                    endTimeMillis = end,
                    timezoneId = zone,
                    timeInBedMinutes = 420,
                    sleepDurationMinutes = 420,
                    sleepScore = 88,
                    sessionType = dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP.name,
                    isCompleted = true
                )
            )
        }
        drainAsync()

        assertThat(viewModel.tagImpacts.value.map { it.tagName }).doesNotContain("Reading")
    }
}
