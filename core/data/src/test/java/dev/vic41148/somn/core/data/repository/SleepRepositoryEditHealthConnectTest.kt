package dev.vic41148.somn.core.data.repository

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SleepRepositoryEditHealthConnectTest {

    private lateinit var database: SleepDatabase
    private lateinit var repository: SleepRepository

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun updateEditedSession_clearsStaleRecordAndAllowsResyncWithEditedBounds() = runBlocking {
        val now = System.currentTimeMillis()
        val start = now - 8 * 3_600_000L
        val end = now - 1 * 3_600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = end,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                isCompleted = true,
                healthConnectRecordId = "old-hc-record"
            )
        )
        // Insert epochs at 30s steps across the edited window so HealthConnectSync can export stages.
        val newStart = start + 600_000L
        val newEnd = end - 600_000L
        val epochs = (0 until 120).map { i ->
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = newStart + i * 30_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.01f
            )
        }
        database.sleepEpochDao().insertAll(epochs)

        val edited = repository.getSession(sessionId)!!.copy(
            startTimeMillis = newStart,
            endTimeMillis = newEnd,
            sleepDurationMinutes = 360,
            timeInBedMinutes = 360,
            editedAtMillis = now
        )
        val previousRecordId = repository.updateEditedSession(edited)
        assertThat(previousRecordId).isEqualTo("old-hc-record")
        assertThat(repository.getSession(sessionId)!!.healthConnectRecordId).isNull()

        var inserted: PreparedSleepRecord? = null
        val gateway = object : HealthConnectGateway {
            override suspend fun isAuthorized() = true
            override suspend fun syncVitals(sessionId: Long, startMillis: Long, endMillis: Long) {}
            override suspend fun readSleepWindows(startMillis: Long, endMillis: Long) =
                emptyList<ExistingSleepWindow>()
            override suspend fun insertSleepRecord(record: PreparedSleepRecord): String {
                inserted = record
                return "new-hc-record"
            }
        }
        val sync = HealthConnectSync(
            gateway = gateway,
            store = object : HealthConnectSyncStore {
                override suspend fun sessionById(id: Long): SleepSession? = repository.getSession(id)
                override suspend fun pendingSessions(endedAfterMillis: Long) = emptyList<SleepSession>()
                override suspend fun recentCompletedSessions(endedAfterMillis: Long) = emptyList<SleepSession>()
                override suspend fun epochs(sessionId: Long): List<SleepEpoch> = repository.getEpochs(sessionId)
                override suspend fun saveRecordId(sessionId: Long, recordId: String) =
                    repository.updateHealthConnectRecordId(sessionId, recordId)
            },
            prefs = object : HealthConnectSyncPrefs {
                override suspend fun enabled() = true
                override suspend fun syncSinceMillis() = 0L
                override suspend fun setSyncSinceMillis(millis: Long) {}
            },
            nowMillis = { now }
        )

        sync.syncSession(sessionId)

        val insertedRecord = inserted ?: error("Expected sleep record insert")
        assertThat(insertedRecord.startMillis).isEqualTo(newStart)
        assertThat(insertedRecord.endMillis).isEqualTo(newEnd)
        assertThat(repository.getSession(sessionId)!!.healthConnectRecordId).isEqualTo("new-hc-record")
    }
}
