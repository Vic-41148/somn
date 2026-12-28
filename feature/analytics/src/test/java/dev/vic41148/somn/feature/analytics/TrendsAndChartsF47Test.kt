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
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrendsAndChartsF47Test {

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
    fun formatTrendValue_neverDoublePrefixesPlusOnPositiveDeltas() {
        assertThat(viewModel.formatTrendValue(0.25f, TrendMetric.DURATION_HOURS, signed = true)).isEqualTo("+15m")
        assertThat(viewModel.formatTrendValue(-0.25f, TrendMetric.DURATION_HOURS, signed = true)).isEqualTo("-15m")
        assertThat(viewModel.formatTrendValue(5f, TrendMetric.SCORE, signed = true)).isEqualTo("+5")
        assertThat(viewModel.formatTrendValue(-5f, TrendMetric.SCORE, signed = true)).isEqualTo("-5")
        assertThat(viewModel.formatTrendValue(4f, TrendMetric.EFFICIENCY, signed = true)).isEqualTo("+4%")
    }

    @Test
    fun trendsRangeRowPreEmptyState_rtlChartBands_rtlPillDrag_andSyncedBreathing() {
        val root = repoRoot()

        val trendsScreen = File(root, "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/TrendsScreen.kt").readText()
        val rangeIdx = trendsScreen.indexOf("TrendRangeRow(")
        // F-13: a single night summarizes cleanly; only an empty range is empty.
        val emptyCheckIdx = trendsScreen.indexOf("if (sessions.size < 1)")
        assertThat(rangeIdx).isGreaterThan(0)
        assertThat(emptyCheckIdx).isGreaterThan(rangeIdx)

        val trendChart = File(root, "core/ui/src/main/java/dev/vic41148/somn/core/ui/components/TrendChart.kt").readText()
        assertThat(trendChart).contains("val left = minOf(x1, x2)")
        assertThat(trendChart).contains("val right = maxOf(x1, x2)")

        val pill = File(root, "core/ui/src/main/java/dev/vic41148/somn/core/ui/components/SlidingPillSelector.kt").readText()
        assertThat(pill).contains("val dragSign = if (isRtl) -1f else 1f")

        val breathing = File(root, "feature/winddown/src/main/java/dev/vic41148/somn/feature/winddown/ui/BreathingExerciseScreen.kt").readText()
        assertThat(breathing).contains("BREATH_INHALE_MS = 4_000L")
        assertThat(breathing).contains("BREATH_HOLD_MS = 7_000L")
        assertThat(breathing).contains("BREATH_EXHALE_MS = 8_000L")
        assertThat(breathing).contains("withFrameNanos")
    }
}
