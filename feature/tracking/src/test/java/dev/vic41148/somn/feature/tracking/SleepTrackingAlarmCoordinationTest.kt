package dev.vic41148.somn.feature.tracking

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.AlarmEntity
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.model.YamnetModelRepository
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.PostpartumFragmentationUseCase
import dev.vic41148.somn.core.domain.usecase.SmartAlarmUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import dev.vic41148.somn.core.notifications.DeepSleepAlertNotifier
import dev.vic41148.somn.core.notifications.HormonalPhaseNotifier
import dev.vic41148.somn.core.notifications.NotificationEngine
import dev.vic41148.somn.core.notifications.PPDRiskNotifier
import dev.vic41148.somn.feature.tracking.service.AlarmEndedSession
import dev.vic41148.somn.feature.tracking.service.AlarmEndedSessionStore
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import dev.vic41148.somn.feature.tracking.service.TrackingState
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
 * Regression tests for F-27:
 * 1. Mid-session alarm edits/disables update SleepTrackingService's watched smart-wake target.
 * 2. Regular alarm fire stops tracking cleanly and finalizes the night so snoozes cannot trigger smart wake.
 * 3. AlarmEndedSessionStore preserves avgBrpm and smart-wake recovery marks sessions non-partial.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class SleepTrackingAlarmCoordinationTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var userProfileRepository: UserProfileRepository
    private lateinit var service: SleepTrackingService

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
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
        userProfileRepository = UserProfileRepository(database.userProfileDao())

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
        service.userProfileRepository = userProfileRepository
    }

    @After
    fun tearDown() {
        runCatching { service.onDestroy() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun `alarm ended marker preserves avgBrpm and smart wake recovery marks night non partial`() = runBlocking {
        val now = System.currentTimeMillis()
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 7 * 3600_000L,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = now - 6 * 3600_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.05f
            )
        )
        // Second epoch: single-epoch stops are now discarded as accidental taps.
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = now - 6 * 3600_000L + 30_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.05f
            )
        )
        AlarmEndedSessionStore.save(
            context,
            AlarmEndedSession(
                sessionId = sessionId,
                startedBySmartWake = true,
                endedAtMillis = now,
                avgBrpm = 14.5f
            )
        )

        val restoredMarker = AlarmEndedSessionStore.get(context, sessionId)
        assertThat(restoredMarker?.avgBrpm).isEqualTo(14.5f)
        assertThat(restoredMarker?.startedBySmartWake).isTrue()

        val hcManager = HealthConnectManager(context)
        val hcRepo = HealthConnectRepository(hcManager, sleepRepository)
        val engine = NotificationEngine(context)
        SleepTrackingViewModel(
            appContext = context,
            sleepRepository = sleepRepository,
            userProfileRepository = userProfileRepository,
            preferencesRepository = preferences,
            healthConnectRepository = hcRepo,
            healthConnectSync = HealthConnectSync(
                HealthConnectGatewayImpl(hcManager, hcRepo),
                sleepRepository,
                preferences
            ),
            alarmRepository = AlarmRepository(database.alarmDao()),
            calculateScore = CalculateSleepScoreUseCase(),
            classifyStage = ClassifySleepStageUseCase(),
            fragmentationUseCase = PostpartumFragmentationUseCase(),
            deepSleepAlertNotifier = DeepSleepAlertNotifier(engine),
            hormonalPhaseNotifier = HormonalPhaseNotifier(engine),
            ppdRiskNotifier = PPDRiskNotifier(engine)
        )

        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (database.sleepSessionDao().getById(sessionId)?.isCompleted == true) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        val completed = database.sleepSessionDao().getById(sessionId)!!
        assertThat(completed.isCompleted).isTrue()
        assertThat(completed.isPartial).isFalse()
        assertThat(completed.avgBreathingRateBrpm).isEqualTo(14.5f)
    }

    @Test
    fun `live alarm disable updates watched target and external alarm fire stops and finalizes tracking`() = runBlocking {
        val alarmId = database.alarmDao().insert(
            AlarmEntity(hour = 7, minute = 0, label = "Wake", isEnabled = true, wakeWindowMinutes = 30)
        )
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = System.currentTimeMillis() - 7 * 3600_000L,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        // Two sleep epochs: sub-2-epoch stops are discarded as accidental taps,
        // and this test needs the alarm-fired path to finalize a real night.
        val epochBase = System.currentTimeMillis() - 6 * 3600_000L
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = epochBase,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.05f
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = epochBase + 30_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.05f
            )
        )

        service.onStartCommand(
            Intent(context, SleepTrackingService::class.java).apply {
                action = SleepTrackingService.ACTION_START
                putExtra(SleepTrackingService.EXTRA_SESSION_ID, sessionId)
                putExtra(SleepTrackingService.EXTRA_TRACKING_MODE, TrackingMode.ACCELEROMETER.name)
            },
            0,
            1
        )

        val armDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < armDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (service.watchedNextAlarmTimeMillis != null) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(service.watchedNextAlarmTimeMillis).isNotNull()

        // Disabling the alarm mid-night must clear the watched smart-wake target live.
        database.alarmDao().setEnabled(alarmId, false)
        val clearDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < clearDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (service.watchedNextAlarmTimeMillis == null) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(service.watchedNextAlarmTimeMillis).isNull()

        // External alarm firing while tracking must stop tracking cleanly and finalize the session.
        database.alarmDao().setEnabled(alarmId, true)
        service.onExternalAlarmFired()
        assertThat(SleepTrackingService.trackingState.value).isEqualTo(TrackingState.IDLE)
        assertThat(service.watchedNextAlarmTimeMillis).isNull()

        val finalizeDeadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < finalizeDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (database.sleepSessionDao().getById(sessionId)?.isCompleted == true) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(database.sleepSessionDao().getById(sessionId)?.isCompleted).isTrue()
    }
}
