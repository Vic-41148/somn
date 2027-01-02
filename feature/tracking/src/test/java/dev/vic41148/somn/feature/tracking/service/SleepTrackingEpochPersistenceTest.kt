package dev.vic41148.somn.feature.tracking.service

import android.content.Context
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.audio.sensor.AccelerometerCollector
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.data.model.YamnetModelRepository
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.SmartAlarmUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class SleepTrackingEpochPersistenceTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var service: SleepTrackingService

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val encryption = EncryptionUtils()
        val preferences = SomnPreferencesRepository(context, encryption)
        val sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        val hcManager = HealthConnectManager(context)
        val hcRepo = HealthConnectRepository(hcManager, sleepRepository)
        val hcSync = HealthConnectSync(
            HealthConnectGatewayImpl(hcManager, hcRepo),
            sleepRepository,
            preferences
        )

        service = Robolectric.buildService(SleepTrackingService::class.java).get()
        service.sleepRepository = sleepRepository
        service.healthConnectSync = hcSync
        service.alarmRepository = AlarmRepository(database.alarmDao())
        service.smartAlarmUseCase = SmartAlarmUseCase()
        service.preferencesRepository = preferences
        service.yamnetModelRepository = YamnetModelRepository(context)
        service.audioClipStore = AudioClipStore(context, encryption)
        service.userProfileRepository = UserProfileRepository(database.userProfileDao())
    }

    @After
    fun tearDown() {
        runCatching { service.onDestroy() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        SleepTrackingService.resetStaticStateForTest()
        database.close()
    }

    @Test
    fun handleEpoch_persistsSmoothedEpochsToRoomAndHoldsLatestAsFinalEpoch() = runBlocking {
        val base = 1_750_000_000_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = base,
                endTimeMillis = 0L,
                isCompleted = false
            )
        )

        // Epoch 1: DEEP, Epoch 2: isolated AWAKE spike, Epoch 3: DEEP.
        // 3-epoch mode smoothing must persist e1=DEEP and e2=DEEP while holding e3 pending.
        service.handleEpoch(
            AccelerometerCollector.EpochData(
                timestampMillis = base + 30_000L,
                movementMagnitude = 0.01f,
                movementVariability = 0.005f
            ),
            sessionId
        )
        service.handleEpoch(
            AccelerometerCollector.EpochData(
                timestampMillis = base + 60_000L,
                movementMagnitude = 0.25f,
                movementVariability = 0.12f
            ),
            sessionId
        )
        service.handleEpoch(
            AccelerometerCollector.EpochData(
                timestampMillis = base + 90_000L,
                movementMagnitude = 0.01f,
                movementVariability = 0.005f
            ),
            sessionId
        )

        val persisted = database.sleepEpochDao().getBySession(sessionId)
        assertThat(persisted).hasSize(2)
        assertThat(persisted[0].timestampMillis).isEqualTo(base + 30_000L)
        assertThat(persisted[0].stage).isEqualTo(SleepStage.DEEP.name)
        assertThat(persisted[1].timestampMillis).isEqualTo(base + 60_000L)
        assertThat(persisted[1].stage).isEqualTo(SleepStage.DEEP.name)

        val held = SleepTrackingService.finalEpoch.value
        assertThat(held).isNotNull()
        assertThat(held!!.timestampMillis).isEqualTo(base + 90_000L)
        assertThat(held.stage).isEqualTo(SleepStage.DEEP)
    }
}
