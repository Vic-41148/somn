package dev.vic41148.somn.feature.tracking

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.audio.AudioClipStore
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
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
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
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
 * Regression tests for F-26: rapid double-tap Start creates only one active session,
 * getActiveSession prefers newest session, and notification ACTION_STOP finalizes the exact
 * active session even when an older uncompleted row exists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class SleepTrackingDuplicateStartTest {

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

    private fun newViewModel(): SleepTrackingViewModel {
        val hcManager = HealthConnectManager(context)
        val hcRepo = HealthConnectRepository(hcManager, sleepRepository)
        val hcSync = HealthConnectSync(
            HealthConnectGatewayImpl(hcManager, hcRepo),
            sleepRepository,
            preferences
        )
        val engine = NotificationEngine(context)
        return SleepTrackingViewModel(
            appContext = context,
            sleepRepository = sleepRepository,
            userProfileRepository = userProfileRepository,
            preferencesRepository = preferences,
            healthConnectRepository = hcRepo,
            healthConnectSync = hcSync,
            alarmRepository = AlarmRepository(database.alarmDao()),
            calculateScore = CalculateSleepScoreUseCase(),
            classifyStage = ClassifySleepStageUseCase(),
            fragmentationUseCase = PostpartumFragmentationUseCase(),
            deepSleepAlertNotifier = DeepSleepAlertNotifier(engine),
            hormonalPhaseNotifier = HormonalPhaseNotifier(engine),
            ppdRiskNotifier = PPDRiskNotifier(engine)
        )
    }

    @Test
    fun `double tapping startTracking creates only one active session`() = runBlocking {
        val vm = newViewModel()
        vm.startTracking(context, TrackingMode.ACCELEROMETER, SessionType.MAIN_SLEEP)
        vm.startTracking(context, TrackingMode.ACCELEROMETER, SessionType.MAIN_SLEEP)

        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (database.sleepSessionDao().getActiveSession() != null) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val allSessions = database.sleepSessionDao().getRecentSessions(10)
        val active = database.sleepSessionDao().getActiveSession()
        assertThat(active).isNotNull()
        // Pump main looper briefly to confirm no second insert raced through
        val settleDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(50)
        while (System.nanoTime() < settleDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val count = database.query("SELECT COUNT(*) FROM sleep_sessions WHERE isCompleted = 0", null).use { c ->
            c.moveToFirst()
            c.getInt(0)
        }
        assertThat(count).isEqualTo(1)
        assertThat(allSessions).isEmpty()
    }

    @Test
    fun `notification stop finalizes newest session by id even if an older uncompleted row exists`() = runBlocking {
        val now = System.currentTimeMillis()
        val olderOrphanId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 48 * 3600_000L,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        val newestId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 10_000L,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )

        service.onStartCommand(
            Intent(context, SleepTrackingService::class.java).apply {
                action = SleepTrackingService.ACTION_START
                putExtra(SleepTrackingService.EXTRA_SESSION_ID, newestId)
                putExtra(SleepTrackingService.EXTRA_TRACKING_MODE, TrackingMode.ACCELEROMETER.name)
            },
            0,
            1
        )
        // Re-sending ACTION_START for the same session must not crash or double-allocate
        service.onStartCommand(
            Intent(context, SleepTrackingService::class.java).apply {
                action = SleepTrackingService.ACTION_START
                putExtra(SleepTrackingService.EXTRA_SESSION_ID, newestId)
                putExtra(SleepTrackingService.EXTRA_TRACKING_MODE, TrackingMode.ACCELEROMETER.name)
            },
            0,
            2
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Two sleep epochs on the newest session: sub-2-epoch stops are now
        // discarded as accidental taps instead of finalizing.
        val epochBase = now - 3600_000L
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = newestId,
                timestampMillis = epochBase,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.05f
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = newestId,
                timestampMillis = epochBase + 30_000L,
                stage = SleepStage.LIGHT.name,
                movementMagnitude = 0.05f
            )
        )

        service.onStartCommand(
            Intent(context, SleepTrackingService::class.java).apply {
                action = SleepTrackingService.ACTION_STOP
                putExtra(SleepTrackingService.EXTRA_FINALIZE_ON_STOP, true)
            },
            0,
            3
        )

        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (database.sleepSessionDao().getById(newestId)?.isCompleted == true) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        assertThat(database.sleepSessionDao().getById(newestId)?.isCompleted).isTrue()
        assertThat(database.sleepSessionDao().getById(olderOrphanId)?.isCompleted).isFalse()
    }

    @Test
    fun `coerceTrackableSessionType maps DIARY to MAIN_SLEEP, COMMUTE to NAP, and preserves sleepKinds`() {
        assertThat(coerceTrackableSessionType(SessionType.DIARY)).isEqualTo(SessionType.MAIN_SLEEP)
        assertThat(coerceTrackableSessionType(SessionType.COMMUTE)).isEqualTo(SessionType.NAP)
        for (type in SessionType.sleepKinds) {
            assertThat(coerceTrackableSessionType(type)).isEqualTo(type)
        }
    }

    @Test
    fun `startTracking coerces COMMUTE to NAP before persisting`() = runBlocking {
        val vm = newViewModel()
        vm.startTracking(context, TrackingMode.ACCELEROMETER, SessionType.COMMUTE)

        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (database.sleepSessionDao().getActiveSession() != null) break
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val active = database.sleepSessionDao().getActiveSession()
        assertThat(active).isNotNull()
        assertThat(active!!.sessionType).isEqualTo(SessionType.NAP.name)
    }

    @Test
    fun `startTracking coerces DIARY to MAIN_SLEEP before persisting`() = runBlocking {
        val vm = newViewModel()
        vm.startTracking(context, TrackingMode.ACCELEROMETER, SessionType.DIARY)

        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (database.sleepSessionDao().getActiveSession() != null) break
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val active = database.sleepSessionDao().getActiveSession()
        assertThat(active).isNotNull()
        assertThat(active!!.sessionType).isEqualTo(SessionType.MAIN_SLEEP.name)
    }
}
