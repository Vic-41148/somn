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
import java.io.File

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

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "core/ui/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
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

    @Test
    fun scoreGating_clockFormatting_somnTheme_andLocalizedStringsAreWiredAcrossScreens() {
        val root = repoRoot()

        val history = File(root, "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/HistoryScreen.kt").readText()
        assertThat(history).contains("showScores = showStreaksScores")
        assertThat(history).contains("if (showScores)")

        val detail = File(root, "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/SessionDetailScreen.kt").readText()
        assertThat(detail).contains("showScores by viewModel.showStreaksScores.collectAsState()")
        assertThat(detail).contains("if (showScores)")
        assertThat(detail).contains("R.string.edit_times")
        assertThat(detail).contains("R.string.session_edited")
        assertThat(detail).contains("HypnogramWithTable(")
        assertThat(detail).contains("R.string.estimated_from_phone_movement")
        assertThat(detail).contains("allowSleepDetailScreenshots by viewModel.allowSleepDetailScreenshots.collectAsState()")
        assertThat(detail).contains("SecureScreen(enabled = !allowSleepDetailScreenshots)")

        val backup = File(root, "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/DataExportBackupScreen.kt").readText()
        assertThat(backup).contains("SecureScreen(enabled = true)")

        val review = File(root, "feature/tracking/src/main/java/dev/vic41148/somn/feature/tracking/ui/MorningReviewScreen.kt").readText()
        assertThat(review).contains("showScores by viewModel.showStreaksScores.collectAsState()")
        assertThat(review).contains("R.string.estimated_from_phone_movement")
        assertThat(review).contains("if (showScores)")

        val circadian = File(root, "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/CircadianInsightsScreen.kt").readText()
        assertThat(circadian).contains("formatClock(time.hour, time.minute, locale, use24h)")

        val dailyLog = File(root, "feature/habits/src/main/java/dev/vic41148/somn/feature/habits/ui/DailyLogScreen.kt").readText()
        assertThat(dailyLog).doesNotContain("Text(\"00:00\"")
        assertThat(dailyLog).contains("LocalTime.of(0, 0).format(timeFormatter)")

        val medLog = File(root, "feature/habits/src/main/java/dev/vic41148/somn/feature/habits/ui/MedicationLogScreen.kt").readText()
        assertThat(medLog).doesNotContain("Text(\"00:00\"")
        assertThat(medLog).contains("LocalTime.of(23, 0).format(timeFormatter)")

        val alarmActivity = File(root, "feature/alarm/src/main/java/dev/vic41148/somn/feature/alarm/ui/AlarmActivity.kt").readText()
        assertThat(alarmActivity).contains("SomnTheme(darkTheme = darkTheme, dynamicColor = useDynamicColor)")
        assertThat(alarmActivity).doesNotContain("MaterialTheme {")

        val weeklyReport = File(root, "core/notifications/src/main/java/dev/vic41148/somn/core/notifications/WeeklyReportGenerator.kt").readText()
        assertThat(weeklyReport).doesNotContain("\"Weekly Sleep Report\"")
    }
}
