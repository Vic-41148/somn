package dev.vic41148.somn.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.domain.model.CaffeineSource
import dev.vic41148.somn.core.domain.model.HabitEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
class HabitLogRolloverTest {

    private lateinit var database: SleepDatabase
    private lateinit var repository: HabitLogRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = HabitLogRepository(database.habitLogDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `getAllLogs has no frozen midnight upper bound and includes entries logged tomorrow`() = runBlocking {
        val tomorrow = LocalDate.now().plusDays(1)
        repository.log(HabitEntry.Caffeine(mg = 100, timeOfDay = LocalTime.of(9, 0), source = CaffeineSource.COFFEE), tomorrow)

        val logs = repository.getAllLogs().first()
        assertThat(logs.any { it.date == tomorrow }).isTrue()
    }
}
