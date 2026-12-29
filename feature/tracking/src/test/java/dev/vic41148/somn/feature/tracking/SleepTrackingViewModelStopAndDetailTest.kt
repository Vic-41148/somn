package dev.vic41148.somn.feature.tracking

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectGatewayImpl
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.PostpartumFragmentationUseCase
import dev.vic41148.somn.core.health.HealthConnectManager
import dev.vic41148.somn.core.notifications.DeepSleepAlertNotifier
import dev.vic41148.somn.core.notifications.HormonalPhaseNotifier
import dev.vic41148.somn.core.notifications.NotificationEngine
import dev.vic41148.somn.core.notifications.PPDRiskNotifier
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Regression tests for F-25: stopping tracking or saving review notes must survive immediate
 * screen pop (`ViewModelStore.clear()`), and `init { loadLastSession() }` must never overwrite
 * an explicit `loadSessionDetail(id)` score/audio state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class SleepTrackingViewModelStopAndDetailTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var sleepRepository: SleepRepository
    private lateinit var preferences: SomnPreferencesRepository
    private lateinit var userProfileRepository: UserProfileRepository

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = SomnPreferencesRepository(context, EncryptionUtils())
        sleepRepository = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        )
        userProfileRepository = UserProfileRepository(database.userProfileDao())
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        SleepTrackingService.resetStaticStateForTest()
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
    fun `stopTracking and updateNotes finish persisting even if ViewModelStore is cleared immediately`() = runBlocking {
        val now = System.currentTimeMillis()
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 6 * 3600_000L,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = now - 5 * 3600_000L,
                stage = SleepStage.DEEP.name,
                movementMagnitude = 0.01f
            )
        )
        // Second epoch: single-epoch stops are now discarded as accidental taps.
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = sessionId,
                timestampMillis = now - 5 * 3600_000L + 30_000L,
                stage = SleepStage.DEEP.name,
                movementMagnitude = 0.01f
            )
        )

        fun clearViaStore(key: String, instance: SleepTrackingViewModel): ViewModelStore {
            val s = ViewModelStore()
            val provider = ViewModelProvider(
                s,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T = instance as T
                }
            )
            provider[key, SleepTrackingViewModel::class.java]
            return s
        }

        val vm = newViewModel()
        val store = clearViaStore("stop_vm", vm)
        vm.stopTracking(context)
        // Simulate immediate NavHost pop tearing down the ViewModelStore before IO finishes.
        store.clear()

        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val row = sleepRepository.getSession(sessionId)
            if (row?.isCompleted == true) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        val completed = sleepRepository.getSession(sessionId)
        assertThat(completed).isNotNull()
        assertThat(completed!!.isCompleted).isTrue()

        val reviewVm = newViewModel()
        val reviewStore = clearViaStore("review_vm", reviewVm)
        reviewVm.updateNotes(sessionId, "Slept soundly")
        reviewStore.clear()

        val noteDeadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < noteDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (sleepRepository.getSession(sessionId)?.notes == "Slept soundly") break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(sleepRepository.getSession(sessionId)?.notes).isEqualTo("Slept soundly")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `loadSessionDetail is not overwritten by init loadLastSession`() = runBlocking {
        val now = System.currentTimeMillis()
        // Yesterday's strong night (score 88) vs an uncompleted/zero-score current night being reviewed.
        database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 30 * 3600_000L,
                endTimeMillis = now - 22 * 3600_000L,
                sleepDurationMinutes = 480,
                timeInBedMinutes = 480,
                sleepEfficiency = 98f,
                deepSleepPercent = 20f,
                remSleepPercent = 22f,
                sleepScore = 90,
                isCompleted = true,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        val todayIncompleteId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 6 * 3600_000L,
                endTimeMillis = 0L,
                sleepScore = 0,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )

        val vm = newViewModel()
        vm.loadSessionDetail(todayIncompleteId)
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }

        // Must never show yesterday's 90 score for todayIncompleteId.
        assertThat(vm.lastScore.value).isNull()
    }

    @Test
    fun `stopTracking discards zero epoch accidental tap session from database`() = runBlocking {
        val base = 1_750_000_000_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = base,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )

        val discardedLatch = CountDownLatch(1)
        val stoppedLatch = CountDownLatch(1)
        val vm = newViewModel()
        vm.stopTracking(
            context = context,
            onStopped = { stoppedLatch.countDown() },
            onDiscarded = { discardedLatch.countDown() }
        )
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!discardedLatch.await(10, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(discardedLatch.count).isEqualTo(0)
        assertThat(stoppedLatch.count).isEqualTo(1)
        assertThat(sleepRepository.getSession(sessionId)).isNull()
    }
}
