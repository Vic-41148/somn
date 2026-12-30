package dev.vic41148.somn.core.data.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.SessionType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SleepSessionDaoPrimaryQueriesTest {

    private lateinit var database: SleepDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun primaryQueries_includeMainDiaryAndShift_excludeNapAndCommute() = runBlocking {
        val base = 1_767_841_200_000L
        val dao = database.sleepSessionDao()
        suspend fun insertType(type: SessionType, offsetHours: Long): Long = dao.insert(
            SleepSessionEntity(
                startTimeMillis = base + offsetHours * 3_600_000L,
                endTimeMillis = base + (offsetHours + 7) * 3_600_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                isCompleted = true,
                sessionType = type.name,
                timezoneId = "UTC"
            )
        )

        val mainId = insertType(SessionType.MAIN_SLEEP, 0)
        val diaryId = insertType(SessionType.DIARY, 24)
        val shiftId = insertType(SessionType.SHIFT, 48)
        val napId = insertType(SessionType.NAP, 72)
        val commuteId = insertType(SessionType.COMMUTE, 96)
        val zeroDurationId = dao.insert(
            SleepSessionEntity(
                startTimeMillis = base + 120 * 3_600_000L,
                endTimeMillis = base + 120 * 3_600_000L + 30_000L,
                sleepDurationMinutes = 0,
                timeInBedMinutes = 0,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )

        val recent = dao.getRecentMainSleepSessions(10).map { it.id }
        val since = dao.getMainSleepSessionsSince(base - 1_000L).map { it.id }
        val observed = dao.observeMainSleepSessions().first().map { it.id }

        assertThat(recent).containsExactly(shiftId, diaryId, mainId).inOrder()
        assertThat(since).containsExactly(shiftId, diaryId, mainId).inOrder()
        assertThat(observed).containsExactly(shiftId, diaryId, mainId).inOrder()
        assertThat(recent).containsNoneOf(napId, commuteId, zeroDurationId)
        assertThat(since).containsNoneOf(napId, commuteId, zeroDurationId)
        assertThat(observed).containsNoneOf(napId, commuteId, zeroDurationId)
    }

    @Test
    fun unsyncedHealthConnectQueries_excludeZeroEpochEntries() = runBlocking {
        val base = 1_767_841_200_000L
        val dao = database.sleepSessionDao()
        val epochDao = database.sleepEpochDao()

        suspend fun insertPending(type: SessionType, offsetHours: Long, hcState: String?): Long = dao.insert(
            SleepSessionEntity(
                startTimeMillis = base + offsetHours * 3_600_000L,
                endTimeMillis = base + (offsetHours + 2) * 3_600_000L,
                sleepDurationMinutes = 120,
                timeInBedMinutes = 120,
                isCompleted = true,
                sessionType = type.name,
                hcSyncState = hcState,
                timezoneId = "UTC"
            )
        )

        val diaryNoEpochs = insertPending(SessionType.DIARY, 0, "PENDING")
        val manualNoEpochs = insertPending(SessionType.MAIN_SLEEP, 4, "PENDING")
        val napNoEpochs = insertPending(SessionType.NAP, 8, null)
        val trackedWithEpoch = insertPending(SessionType.MAIN_SLEEP, 12, "PENDING")
        epochDao.insertAll(
            listOf(
                SleepEpochEntity(
                    sessionId = trackedWithEpoch,
                    timestampMillis = base + 12 * 3_600_000L,
                    stage = "LIGHT",
                    movementMagnitude = 0.01f
                )
            )
        )

        val count = dao.observeUnsyncedToHealthConnectCount().first()
        val queue = dao.getUnsyncedCompletedSessions(base - 1_000L).map { it.id }

        assertThat(count).isEqualTo(1)
        assertThat(queue).containsExactly(trackedWithEpoch)
        assertThat(queue).containsNoneOf(diaryNoEpochs, manualNoEpochs, napNoEpochs)
    }
}
