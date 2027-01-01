package dev.vic41148.somn.feature.analytics

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.TimeFormatPreference
import dev.vic41148.somn.core.domain.usecase.ChronotypeAssessmentUseCase
import dev.vic41148.somn.core.domain.usecase.SeasonalAnalysisUseCase
import dev.vic41148.somn.core.domain.usecase.SocialJetLagUseCase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiLocalizationAndThemeF49Test {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var prefs: SomnPreferencesRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = SomnPreferencesRepository(context, EncryptionUtils())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun circadianViewModel_exposesTimeFormatPreferenceForMidpointFormatting() = runBlocking {
        prefs.updateTimeFormatPreference(TimeFormatPreference.TWELVE_HOUR)
        val sleepRepo = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        val vm = CircadianViewModel(
            sleepRepository = sleepRepo,
            userProfileRepository = UserProfileRepository(database.userProfileDao()),
            preferencesRepository = prefs,
            chronotypeAssessmentUseCase = ChronotypeAssessmentUseCase(),
            socialJetLagUseCase = SocialJetLagUseCase(),
            seasonalAnalysisUseCase = SeasonalAnalysisUseCase()
        )
        assertThat(vm.timeFormatPreference.first { it == TimeFormatPreference.TWELVE_HOUR })
            .isEqualTo(TimeFormatPreference.TWELVE_HOUR)
    }
}
