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
import kotlinx.coroutines.runBlocking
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
            Thread.sleep(20)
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
            Thread.sleep(20)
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
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }

        // Must never show yesterday's 90 score for todayIncompleteId.
        assertThat(vm.lastScore.value).isNull()
    }

    @Test
    fun `stopTracking passes historical bedtime variance and excludes terminal stop pickup lift`() = runBlocking {
        val utc = java.time.ZoneId.of("UTC")
        val baseDay = java.time.ZonedDateTime.of(2026, 12, 20, 23, 0, 0, 0, utc)
        for (d in 0L until 5L) {
            val s = baseDay.plusDays(d).toInstant().toEpochMilli()
            database.sleepSessionDao().insert(
                SleepSessionEntity(
                    startTimeMillis = s,
                    endTimeMillis = s + 8 * 3600_000L,
                    sleepDurationMinutes = 480,
                    timeInBedMinutes = 480,
                    sleepEfficiency = 95f,
                    sleepScore = 88,
                    isCompleted = true,
                    sessionType = SessionType.MAIN_SLEEP.name,
                    timezoneId = "UTC"
                )
            )
        }
        val activeStart = System.currentTimeMillis() - (System.currentTimeMillis() % 86_400_000L) - 3_600_000L // 23:00 UTC
        val activeId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = activeStart,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        // Varied movement epochs ending with a synthetic lift-insert artifact right before stop.
        for (i in 0 until 10) {
            database.sleepEpochDao().insert(
                SleepEpochEntity(
                    sessionId = activeId,
                    timestampMillis = activeStart + i * 30_000L,
                    stage = SleepStage.LIGHT.name,
                    movementMagnitude = if (i % 2 == 0) 0.02f else 0.06f,
                    movementVariability = if (i % 2 == 0) 0.01f else 0.03f,
                    vecRms = 0.02f,
                    featureVersion = 2
                )
            )
        }
        database.sleepEpochDao().insert(
            SleepEpochEntity(
                sessionId = activeId,
                timestampMillis = System.currentTimeMillis() - 10_000L,
                stage = SleepStage.AWAKE.name,
                movementMagnitude = 1.66f,
                movementVariability = 1.0f,
                vecRms = null,
                deltaThetaMaxDeg = null,
                featureVersion = null
            )
        )

        val vm = newViewModel()
        var stopped = false
        vm.stopTracking(context, onStopped = { stopped = true })
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && !stopped) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertThat(stopped).isTrue()
        val completed = sleepRepository.getSession(activeId)!!
        assertThat(completed.wakeEvents).isEqualTo(0)
        assertThat(vm.lastScore.value).isNotNull()
        assertThat(vm.lastScore.value!!.consistencyScore).isAtLeast(95)
    }

    @Test
    fun `stopTracking passes phone placement into efficiencyNotEstimated`() = runBlocking {
        preferences.updatePhonePlacement(dev.vic41148.somn.core.domain.model.PhonePlacement.UNDER_PILLOW)
        val now = System.currentTimeMillis()
        val start = now - 3600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        // IQR = 0.0015f, p75 = 0.0030f: flat under MATTRESS (1.0x), valid under UNDER_PILLOW (0.55x).
        for (i in 0 until 20) {
            database.sleepEpochDao().insert(
                SleepEpochEntity(
                    sessionId = sessionId,
                    timestampMillis = start + i * 30_000L,
                    stage = SleepStage.LIGHT.name,
                    movementMagnitude = if (i % 2 == 0) 0.0015f else 0.0030f,
                    movementVariability = if (i % 2 == 0) 0.0010f else 0.0020f
                )
            )
        }

        val vm = newViewModel()
        var stopped = false
        vm.stopTracking(context, onStopped = { stopped = true })
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && !stopped) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertThat(stopped).isTrue()
        assertThat(vm.lastScore.value).isNotNull()
        assertThat(vm.lastScore.value!!.efficiencyScore).isGreaterThan(0)
    }

    @Test
    fun `stopTracking leaves NAP unscored with zero sleepScore and null lastScore`() = runBlocking {
        val now = System.currentTimeMillis()
        val start = now - 30 * 60_000L
        val napId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.NAP.name,
                timezoneId = "UTC"
            )
        )
        for (i in 0 until 20) {
            database.sleepEpochDao().insert(
                SleepEpochEntity(
                    sessionId = napId,
                    timestampMillis = start + i * 30_000L,
                    stage = SleepStage.LIGHT.name,
                    movementMagnitude = if (i % 2 == 0) 0.02f else 0.05f,
                    movementVariability = if (i % 2 == 0) 0.01f else 0.03f
                )
            )
        }

        val vm = newViewModel()
        var stopped = false
        vm.stopTracking(context, onStopped = { stopped = true })
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && !stopped) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertThat(stopped).isTrue()
        assertThat(sleepRepository.getSession(napId)!!.sleepScore).isEqualTo(0)
        assertThat(vm.lastScore.value).isNull()
    }

    @Test
    fun `observeLastSession and loadSessionDetail match persisted profile-adjusted score`() = runBlocking {
        database.userProfileDao().upsert(
            dev.vic41148.somn.core.data.database.entity.UserProfileEntity(
                targetSleepHours = 8.0f,
                lifeStage = dev.vic41148.somn.core.domain.model.LifeStage.PREGNANT.name,
                pregnancyTrimester = 3,
                onboardingCompleted = true
            )
        )
        val now = System.currentTimeMillis()
        val start = now - 6 * 3600_000L
        val sessionId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = start,
                endTimeMillis = 0L,
                isCompleted = false,
                sessionType = SessionType.MAIN_SLEEP.name,
                timezoneId = "UTC"
            )
        )
        for (i in 0 until 720) {
            database.sleepEpochDao().insert(
                SleepEpochEntity(
                    sessionId = sessionId,
                    timestampMillis = start + i * 30_000L,
                    stage = SleepStage.LIGHT.name,
                    movementMagnitude = if (i % 2 == 0) 0.02f else 0.05f,
                    movementVariability = if (i % 2 == 0) 0.01f else 0.03f
                )
            )
        }

        val stopVm = newViewModel()
        var stopped = false
        stopVm.stopTracking(context, onStopped = { stopped = true })
        val stopDeadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < stopDeadline && !stopped) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertThat(stopped).isTrue()
        val persisted = sleepRepository.getSession(sessionId)!!

        val homeVm = newViewModel()
        val homeDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < homeDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (homeVm.lastScore.value != null) break
            Thread.sleep(20)
        }
        assertThat(homeVm.lastScore.value).isNotNull()
        assertThat(homeVm.lastScore.value!!.totalScore).isEqualTo(persisted.sleepScore)
        assertThat(homeVm.lastScore.value!!.explanation).contains("${persisted.sleepScore}")

        val detailVm = newViewModel()
        detailVm.loadSessionDetail(sessionId)
        val detailDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < detailDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (detailVm.lastScore.value != null) break
            Thread.sleep(20)
        }
        assertThat(detailVm.lastScore.value).isNotNull()
        assertThat(detailVm.lastScore.value!!.totalScore).isEqualTo(persisted.sleepScore)
        assertThat(detailVm.lastScore.value!!.explanation).isEqualTo(homeVm.lastScore.value!!.explanation)
    }

    @Test
    fun `observeLastSession and loadSessionDetail use diary explanation for DIARY sessions`() = runBlocking {
        val now = System.currentTimeMillis()
        val diaryId = database.sleepSessionDao().insert(
            SleepSessionEntity(
                startTimeMillis = now - 8 * 3600_000L,
                endTimeMillis = now - 3600_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 420,
                sleepEfficiency = 100f,
                sleepScore = 76,
                moodRating = 4,
                isCompleted = true,
                sessionType = SessionType.DIARY.name,
                timezoneId = "UTC"
            )
        )

        val homeVm = newViewModel()
        val homeDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < homeDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (homeVm.lastScore.value != null) break
            Thread.sleep(20)
        }
        val homeScore = homeVm.lastScore.value!!
        assertThat(homeScore.totalScore).isEqualTo(76)
        assertThat(homeScore.explanation.lowercase()).contains("diary")
        assertThat(homeScore.explanation.lowercase()).doesNotContain("efficiency")
        assertThat(homeScore.explanation.lowercase()).doesNotContain("deep sleep")
        assertThat(homeScore.explanation.lowercase()).doesNotContain("consistency")

        val detailVm = newViewModel()
        detailVm.loadSessionDetail(diaryId)
        val detailDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < detailDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (detailVm.lastScore.value != null) break
            Thread.sleep(20)
        }
        assertThat(detailVm.lastScore.value!!.explanation).isEqualTo(homeScore.explanation)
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

        val discardedLatch = java.util.concurrent.CountDownLatch(1)
        val stoppedLatch = java.util.concurrent.CountDownLatch(1)
        val vm = newViewModel()
        vm.stopTracking(
            context = context,
            onStopped = { stoppedLatch.countDown() },
            onDiscarded = { discardedLatch.countDown() }
        )
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (!discardedLatch.await(10, java.util.concurrent.TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(discardedLatch.count).isEqualTo(0)
        assertThat(stoppedLatch.count).isEqualTo(1)
        assertThat(sleepRepository.getSession(sessionId)).isNull()
    }
}
