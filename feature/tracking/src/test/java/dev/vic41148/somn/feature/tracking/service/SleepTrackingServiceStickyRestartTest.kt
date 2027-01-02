package dev.vic41148.somn.feature.tracking.service

import android.content.Context
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.model.YamnetModelRepository
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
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

/**
 * Regression tests for F-11: when Android restarts SleepTrackingService after an OS kill
 * (START_STICKY with a null intent), it must resume any active session in the DB or stop
 * itself cleanly instead of lingering as a zombie foreground service.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class SleepTrackingServiceStickyRestartTest {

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
        database.close()
    }

    @Test
    fun nullIntentWithActiveSession_resumesTrackingAndForeground() {
        val activeId = runBlocking {
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = System.currentTimeMillis() - 600_000L,
                    endTimeMillis = 0L,
                    isCompleted = false
                )
            )
        }

        service.onStartCommand(null, 0, 1)

        assertThat(pumpUntil(3_000) {
            SleepTrackingService.trackingState.value == TrackingState.TRACKING &&
                SleepTrackingService.currentSessionId.value == activeId
        }).isTrue()
        assertThat(Shadows.shadowOf(service).isStoppedBySelf).isFalse()
    }

    @Test
    fun nullIntentWithNoActiveSession_stopsSelfCleanly() {
        service.onStartCommand(null, 0, 1)

        assertThat(pumpUntil(3_000) { Shadows.shadowOf(service).isStoppedBySelf }).isTrue()
        assertThat(SleepTrackingService.trackingState.value).isEqualTo(TrackingState.IDLE)
    }

    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }
}
