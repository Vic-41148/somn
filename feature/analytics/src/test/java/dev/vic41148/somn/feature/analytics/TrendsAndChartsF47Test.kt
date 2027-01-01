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

    @Test
    fun formatTrendValue_neverDoublePrefixesPlusOnPositiveDeltas() {
        assertThat(viewModel.formatTrendValue(0.25f, TrendMetric.DURATION_HOURS, signed = true)).isEqualTo("+15m")
        assertThat(viewModel.formatTrendValue(-0.25f, TrendMetric.DURATION_HOURS, signed = true)).isEqualTo("-15m")
        assertThat(viewModel.formatTrendValue(5f, TrendMetric.SCORE, signed = true)).isEqualTo("+5")
        assertThat(viewModel.formatTrendValue(-5f, TrendMetric.SCORE, signed = true)).isEqualTo("-5")
        assertThat(viewModel.formatTrendValue(4f, TrendMetric.EFFICIENCY, signed = true)).isEqualTo("+4%")
    }
}
