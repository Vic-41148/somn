package dev.vic41148.somn.feature.analytics

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.TagRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ChronotypeAssessmentUseCase
import dev.vic41148.somn.core.domain.usecase.ExportCsvUseCase
import dev.vic41148.somn.core.domain.usecase.ManualSessionUseCase
import dev.vic41148.somn.core.domain.usecase.SeasonalAnalysisUseCase
import dev.vic41148.somn.core.domain.usecase.SocialJetLagUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Regression tests for F-39:
 * 1. CircadianViewModel must clear `isLoading` even when `userProfile` is null.
 * 2. AnalyticsViewModel.ensureDefaultTags() seeds default tags for fresh users visiting Session Detail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class CircadianAndTagsTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var sleepRepository: SleepRepository
    private lateinit var tagRepository: TagRepository
    private lateinit var userProfileRepository: UserProfileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        preferences = SomnPreferencesRepository(context, encryption)
        sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        tagRepository = TagRepository(database.tagDao())
        userProfileRepository = UserProfileRepository(database.userProfileDao())
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun `circadian viewModel clears loading when profile is null instead of spinning forever`() {
        val vm = CircadianViewModel(
            sleepRepository = sleepRepository,
            userProfileRepository = userProfileRepository,
            preferencesRepository = preferences,
            chronotypeAssessmentUseCase = ChronotypeAssessmentUseCase(),
            socialJetLagUseCase = SocialJetLagUseCase(),
            seasonalAnalysisUseCase = SeasonalAnalysisUseCase()
        )

        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (!vm.isLoading.value) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        assertThat(vm.isLoading.value).isFalse()
        assertThat(vm.chronotypeAssessment.value).isNull()
    }

    @Test
    fun `ensureDefaultTags seeds default tags for fresh users before visiting Habits`() = runBlocking {
        val hcManager = HealthConnectManager(context)
        val hcRepo = HealthConnectRepository(hcManager, sleepRepository)
        val vm = AnalyticsViewModel(
            sleepRepository = sleepRepository,
            tagRepository = tagRepository,
            exportCsv = ExportCsvUseCase(),
            audioClipStore = AudioClipStore(context, EncryptionUtils()),
            preferencesRepository = preferences,
            manualSessionUseCase = ManualSessionUseCase(),
            userProfileRepository = userProfileRepository,
            calculateSleepScoreUseCase = CalculateSleepScoreUseCase(),
            healthConnectSync = HealthConnectSync(
                HealthConnectGatewayImpl(hcManager, hcRepo),
                sleepRepository,
                preferences
            ),
            healthConnectRepository = hcRepo
        )
        assertThat(tagRepository.observeAllTags().first()).isEmpty()

        vm.ensureDefaultTags()
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (tagRepository.observeAllTags().first().isNotEmpty()) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        assertThat(tagRepository.observeAllTags().first()).isNotEmpty()
    }
}
