package dev.vic41148.somn.feature.tracking.service

import dev.vic41148.somn.core.ui.localization.withAppLocale
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import android.content.pm.PackageManager
import dev.vic41148.somn.core.audio.AudioCollector
import dev.vic41148.somn.core.audio.AudioEventClassifier
import dev.vic41148.somn.core.audio.BedroomAudioClassifier
import dev.vic41148.somn.core.audio.BreathingRateEstimator
import dev.vic41148.somn.core.audio.ShadowBreathingV2Estimator
import dev.vic41148.somn.core.audio.TimestampedAudioChunk
import dev.vic41148.somn.core.audio.SnoringNudgeController
import dev.vic41148.somn.core.audio.SonarCollector
import dev.vic41148.somn.core.audio.YamnetAudioClassifier
import dev.vic41148.somn.core.data.diagnostics.SensingDiagnosticLogStore
import dev.vic41148.somn.core.domain.usecase.CausalSmartWakeDetector
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import dev.vic41148.somn.core.data.model.YamnetModelRepository
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.SmartAlarmUseCase
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import dev.vic41148.somn.feature.alarm.service.AlarmService
import dev.vic41148.somn.core.audio.sensor.AccelerometerCollector
import dev.vic41148.somn.core.audio.sensor.overlapsMotionSpike
import dagger.hilt.android.AndroidEntryPoint
import dev.vic41148.somn.feature.tracking.buildCompletedSession
import dev.vic41148.somn.feature.tracking.finalizeEpochsAdaptively
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service that manages the overnight sleep tracking session.
 *
 * Supports two movement sensor modes:
 *  - [TrackingMode.ACCELEROMETER] - phone accelerometer (default, low battery)
 *  - [TrackingMode.SONAR] - ultrasonic Doppler sonar (contactless, higher battery)
 *
 * The active mode is selected at session start via [ACTION_START] extras and
 * never switched mid-session (except automatic SNR-based fallback from sonar).
 */
@AndroidEntryPoint
class SleepTrackingService : Service() {

    @Inject lateinit var sleepRepository: SleepRepository
    @Inject lateinit var healthConnectSync: HealthConnectSync
    @Inject lateinit var alarmRepository: AlarmRepository
    @Inject lateinit var smartAlarmUseCase: SmartAlarmUseCase
    @Inject lateinit var preferencesRepository: SomnPreferencesRepository
    @Inject lateinit var yamnetModelRepository: YamnetModelRepository
    @Inject lateinit var audioClipStore: dev.vic41148.somn.core.data.audio.AudioClipStore
    @Inject lateinit var userProfileRepository: dev.vic41148.somn.core.data.repository.UserProfileRepository

    private var snoreNudgeEnabled = true
    private var smartWakeMinMagnitude = 0f
    private var smartWakeEnabled = true

    private val classifyStage = ClassifySleepStageUseCase()
    // Rebuilt per-session in startTracking() once yamnetClassificationEnabled is read. It starts
    // ZCR-only so there is never a window where this is uninitialized.
    private var audioEventClassifier = AudioEventClassifier()
    private var yamnetClassifier: BedroomAudioClassifier? = null
    private val yamnetLock = Any()
    private val breathingRateEstimator = BreathingRateEstimator()
    private val shadowBreathingV2 = ShadowBreathingV2Estimator()
    private val shadowCausalSmartWake = CausalSmartWakeDetector()
    private val audioDropsTotal = AtomicInteger(0)
    private val audioResetsTotal = AtomicInteger(0)
    private val rejectedAudioCounts = ConcurrentHashMap<String, Int>()
    private var activeDiagnosticSessionId: Long? = null
    private var activeAudioSourceName: String = "MIC_OFF"
    private lateinit var accelerometerCollector: AccelerometerCollector
    private lateinit var audioCollector: AudioCollector
    private lateinit var snoringNudgeController: SnoringNudgeController
    private lateinit var sonarCollector: SonarCollector

    private var brpmSum = 0
    private var brpmCount = 0

    // 4.6: per-epoch breathing estimates buffered between epochs for corroboration.
    private val epochBreathLock = Any()
    private var epochBrpmSum = 0.0
    private var epochBrpmCount = 0
    private var epochCvSum = 0.0
    private var epochCvCount = 0
    private var epochConfSum = 0.0
    private var epochConfCount = 0
    private var lastMotionEpochInsertMillis = 0L

    // 3.2: recent bump/vibration spike timestamps (oldest first), written by the
    // motion collector coroutine and read by the audio coroutine - hence the lock.
    // Audio events close seconds after they start, so spikes are kept for minutes.
    private val motionSpikeLock = Any()
    private val recentMotionSpikes = ArrayDeque<Long>()

    // ── Stage smoothing state (3-epoch mode filter) ───────────────────
    // smoothStages() smooths epoch i against [i-1, i, i+1], so an epoch cannot persist
    // until its successor is classified. The latest raw epoch is held back and, on each
    // new epoch, the previous one is written smoothed against [prevprev, prev, current]. The
    // final epoch has no successor and is flushed raw when tracking stops - matching
    // smoothStages()'s "first and last epochs are never replaced" semantics.
    //
    // Who flushes it: the ViewModel's stopTracking() writes it (via the [finalEpoch] companion
    // flow) in the normal user-stop path. The service itself only flushes asynchronously for the
    // non-ViewModel stop paths (smart-alarm early wake, onDestroy). It must NEVER flush with
    // runBlocking on the main thread. That blocks main while Room queries from the ViewModel
    // coroutine are in flight. It wedges Room executors so every later query (including the
    // morning health alerts in notifyMorningAlerts) hangs forever.
    private var pendingRawEpoch: SleepEpoch? = null
    private var prevPrevStage: SleepStage? = null
    private var prevStage: SleepStage? = null

    // True when ACTION_STOP stops this service instance. The ViewModel owns the
    // final-epoch flush in that path, so onDestroy must not race it by flushing too.
    private var stopViaActionStop = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var sessionJob: kotlinx.coroutines.CompletableJob? = null
    private val serviceScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, e ->
            // Any uncaught collector/loop failure (e.g. a Room write error mid-session) must
            // degrade to a logged warning - never take the whole process down.
            android.util.Log.e("SleepTrackingService", "Uncaught tracking coroutine failure", e)
        }
    )
    private var collectionJob: Job? = null
    private var audioJob: Job? = null

    @Volatile
    private var nextAlarm: Alarm? = null
    @Volatile
    private var nextAlarmTimeMillis: Long? = null

    internal val watchedNextAlarmTimeMillis: Long?
        get() = nextAlarmTimeMillis

    companion object {
        const val CHANNEL_ID      = "sleep_tracking_channel"
        const val ALERT_CHANNEL_ID = "sleep_alerts_channel"
        const val NOTIFICATION_ID = 1001
        const val MOTION_EPOCH_DEBOUNCE_MS = 30_000L
        /** F-9: placement/settle lifts in the first minute never insert epochs. */
        const val LIFT_PLACEMENT_QUIET_MS = 60_000L
        const val ACTION_START    = "dev.vic41148.somn.action.START_TRACKING"
        const val ACTION_STOP     = "dev.vic41148.somn.action.STOP_TRACKING"
        // Marks the notification-only stop path. The ViewModel's Wake Up path sends ACTION_STOP
        // without it and owns finalization itself; without this flag the service would finalize
        // the same session concurrently (F15).
        const val EXTRA_FINALIZE_ON_STOP = "dev.vic41148.somn.extra.FINALIZE_ON_STOP"
        const val EXTRA_SESSION_ID    = "session_id"
        const val EXTRA_TRACKING_MODE = "tracking_mode"
        // Tapping the ongoing tracking notification opens MainActivity with this extra set, so
        // the NavGraph can land straight on the tracking screen (Wake Up button) instead of the
        // Home dead-end. Carried on the launcher intent so the service never imports app classes.
        const val EXTRA_OPEN_TRACKING = "dev.vic41148.somn.extra.OPEN_TRACKING"
        // Home-screen tracking-toggle widget tap while idle: MainActivity opens with this extra,
        // HomeScreen auto-starts with moon defaults and lands on tracking. Foreground by then,
        // so the FGS start is legal. Consumed on first read, never double-starts.
        const val EXTRA_START_TRACKING = "dev.vic41148.somn.extra.START_TRACKING"
        // State-change ping for the tracking-toggle widget. feature:tracking cannot import the
        // app-module widget, so this goes out as a package-explicit broadcast (allowed on all
        // API levels, unlike manifest-registered implicit receivers) and the widget re-renders
        // immediately instead of waiting for the 30-minute update tick.
        const val ACTION_TRACKING_STATE_CHANGED = "dev.vic41148.somn.action.TRACKING_STATE_CHANGED"

        fun notifyTrackingStateChanged(context: Context) {
            dev.vic41148.somn.core.data.widget.WidgetRefresher.notifyAction(
                context,
                ACTION_TRACKING_STATE_CHANGED
            )
        }

        // REL-02: the last epoch held back by the 3-epoch smoothing filter. The ViewModel's
        // stopTracking() and its incomplete-session recovery (finalizeIncompleteSession) read it
        // and write it themselves (see the stage-smoothing note above) so the service never blocks
        // the main thread with a runBlocking flush. The ViewModel clears it after
        // writing, or the service clears it after its own async flush.
        private val _finalEpoch = MutableStateFlow<SleepEpoch?>(null)
        val finalEpoch: StateFlow<SleepEpoch?> = _finalEpoch.asStateFlow()

        fun clearFinalEpoch() {
            _finalEpoch.value = null
        }

        private val _trackingState = MutableStateFlow(TrackingState.IDLE)
        val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

        private val _currentSessionId = MutableStateFlow<Long?>(null)
        val currentSessionId: StateFlow<Long?> = _currentSessionId.asStateFlow()

        private val _currentAvgBrpm = MutableStateFlow<Float?>(null)
        val currentAvgBrpm: StateFlow<Float?> = _currentAvgBrpm.asStateFlow()

        // D4: low breathing estimates count minutes for Morning Review instead of
        // firing a 3 a.m. notification. Reset at session start, kept after stop so
        // the review of the just-ended session can still read it.
        val lowBreathMinutesCounter = LowBreathMinutesCounter()
        private val _lowBreathRateSummary = MutableStateFlow<LowBreathRateSummary?>(null)
        val lowBreathRateSummary: StateFlow<LowBreathRateSummary?> = _lowBreathRateSummary.asStateFlow()

        // 3.1: set when adaptive finalization detects a flat, nightstand-like signal.
        private val _lowMovementSignalSessionId = MutableStateFlow<Long?>(null)
        val lowMovementSignalSessionId: StateFlow<Long?> = _lowMovementSignalSessionId.asStateFlow()

        internal fun reportLowMovementSignal(sessionId: Long) {
            _lowMovementSignalSessionId.value = sessionId
        }

        // 4.6: per-epoch breathing corroboration snapshots collected during tracking.
        private val epochCorroborationBySession =
            java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentHashMap<Long, dev.vic41148.somn.core.domain.usecase.EpochCorroborationSignal>>()

        internal fun recordEpochCorroboration(
            sessionId: Long,
            signal: dev.vic41148.somn.core.domain.usecase.EpochCorroborationSignal
        ) {
            epochCorroborationBySession
                .computeIfAbsent(sessionId) { java.util.concurrent.ConcurrentHashMap() }[signal.timestampMillis] = signal
        }

        internal fun consumeEpochCorroboration(
            sessionId: Long
        ): Map<Long, dev.vic41148.somn.core.domain.usecase.EpochCorroborationSignal> =
            epochCorroborationBySession.remove(sessionId)?.toMap() ?: emptyMap()

        internal fun clearEpochCorroboration(sessionId: Long) {
            epochCorroborationBySession.remove(sessionId)
        }

        private val _activeTrackingMode = MutableStateFlow(TrackingMode.ACCELEROMETER)
        val activeTrackingMode: StateFlow<TrackingMode> = _activeTrackingMode.asStateFlow()

        // 3.3: true only when the session tracked via Sonar without falling back to accelerometer.
        private val _sessionUsedSonar = MutableStateFlow(false)
        val sessionUsedSonar: StateFlow<Boolean> = _sessionUsedSonar.asStateFlow()

        private val _sonarCalibrationState = MutableStateFlow(
            SonarCollector.SonarCalibrationState.IDLE)
        val sonarCalibrationState: StateFlow<SonarCollector.SonarCalibrationState> =
            _sonarCalibrationState.asStateFlow()

        /** True if the microphone failed to initialize this session. Audio events/BRPM/snoring nudge will not fire. */
        private val _audioRecordingFailed = MutableStateFlow(false)
        val audioRecordingFailed: StateFlow<Boolean> = _audioRecordingFailed.asStateFlow()

        // 3.2: audio events suppressed because they overlapped a bump/vibration
        // spike. Diagnostic only, reset per session; the count also lands in logcat.
        private val _droppedBumpAudioEvents = MutableStateFlow(0)
        val droppedBumpAudioEvents: StateFlow<Int> = _droppedBumpAudioEvents.asStateFlow()

        fun resetDroppedBumpAudioEvents() {
            _droppedBumpAudioEvents.value = 0
        }

        @androidx.annotation.VisibleForTesting
        fun setTrackingStateForTest(state: TrackingState) {
            _trackingState.value = state
        }

        @androidx.annotation.VisibleForTesting
        fun resetStaticStateForTest() {
            _trackingState.value = TrackingState.IDLE
            _currentSessionId.value = null
            _finalEpoch.value = null
            _currentAvgBrpm.value = null
            _lowBreathRateSummary.value = null
            _lowMovementSignalSessionId.value = null
            _activeTrackingMode.value = TrackingMode.ACCELEROMETER
            _sessionUsedSonar.value = false
            _audioRecordingFailed.value = false
            _droppedBumpAudioEvents.value = 0
            lowBreathMinutesCounter.reset()
            epochCorroborationBySession.clear()
        }

        fun startTracking(
            context: Context,
            sessionId: Long,
            mode: TrackingMode = TrackingMode.ACCELEROMETER
        ) {
            val intent = Intent(context, SleepTrackingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_TRACKING_MODE, mode.name)
            }
            context.startForegroundService(intent)
        }

        fun stopTracking(context: Context) {
            val intent = Intent(context, SleepTrackingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        initCollectorsIfNeeded()
        createNotificationChannel()
        serviceScope.launch {
            preferencesRepository.snoreNudgeEnabled.collect { snoreNudgeEnabled = it }
        }
        serviceScope.launch {
            preferencesRepository.smartWakeMinMagnitude.collect { smartWakeMinMagnitude = it }
        }
        serviceScope.launch {
            preferencesRepository.smartWakeEnabled.collect { smartWakeEnabled = it }
        }
    }

    private fun initCollectorsIfNeeded() {
        if (!::accelerometerCollector.isInitialized) accelerometerCollector = AccelerometerCollector(this)
        if (!::audioCollector.isInitialized) audioCollector = AudioCollector(this)
        if (!::snoringNudgeController.isInitialized) snoringNudgeController = SnoringNudgeController(this)
        if (!::sonarCollector.isInitialized) sonarCollector = SonarCollector(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            null -> {
                // START_STICKY restart after an OS kill (F-11): Android restarts the service
                // with a null intent. Promote foreground promptly, then resume the active DB
                // session if one exists; otherwise stop cleanly so no zombie notification stays up.
                if (intent == null && _trackingState.value != TrackingState.TRACKING) {
                    try {
                        startTrackingForeground()
                    } catch (e: Exception) {
                        android.util.Log.e("SleepTrackingService", "Failed foreground resume after OS kill", e)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    serviceScope.launch {
                        val active = runCatching { sleepRepository.getActiveSession() }.getOrNull()
                        if (active == null) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return@launch
                        }
                        val mode = runCatching { preferencesRepository.trackingMode.first() }
                            .getOrDefault(TrackingMode.ACCELEROMETER)
                        startTracking(active.id, mode)
                    }
                }
            }
            ACTION_START -> {
                val sessionId = intent.getLongExtra(EXTRA_SESSION_ID, -1)
                val modeName  = intent.getStringExtra(EXTRA_TRACKING_MODE) ?: TrackingMode.ACCELEROMETER.name
                val mode      = try { TrackingMode.valueOf(modeName) } catch (_: Exception) { TrackingMode.ACCELEROMETER }
                if (sessionId != -1L) {
                    try {
                        startTrackingForeground()
                        startTracking(sessionId, mode)
                    } catch (e: Exception) {
                        // A failed foreground promotion or synchronous session-start error must
                        // never take the whole app down with it - stop cleanly so the system
                        // does not kill the process for a service that started but never went
                        // foreground. The un-finished session is recovered later by REL-02's
                        // incomplete-session finalization. Coroutine-level failures launched by
                        // startTracking() are absorbed by serviceScope's CoroutineExceptionHandler.
                        android.util.Log.e("SleepTrackingService", "Failed to start tracking session", e)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                }
            }
            ACTION_STOP -> {
                // Capture before stopTracking() clears them. The notification action is a real
                // stop path with no live ViewModel, so we must finalize the session here or the
                // night stays isCompleted=0 and never appears in History/export (F15). The
                // ViewModel's Wake Up path omits EXTRA_FINALIZE_ON_STOP and finalizes itself.
                val finalizeHere = intent.getBooleanExtra(EXTRA_FINALIZE_ON_STOP, false)
                val sessionId = _currentSessionId.value
                val avgBrpm = _currentAvgBrpm.value
                val finalEpoch = _finalEpoch.value
                stopViaActionStop = true
                stopTracking(flushFinalEpochHere = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (!finalizeHere) {
                    stopSelf()
                    return START_STICKY
                }
                // Independent scope: onDestroy() cancels serviceScope, so this work would die
                // with it if launched there.
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        finalizeSessionAfterStop(sessionId, avgBrpm, finalEpoch)
                    } catch (e: Exception) {
                        android.util.Log.e("SleepTrackingService", "Failed to finalize on ACTION_STOP", e)
                    } finally {
                        stopSelf()
                    }
                }
            }
        }
        return START_STICKY
    }

    /**
     * Promotes the service to foreground using the correct [android.app.Service.startForeground]
     * overload for the running API level. The overload dispatch needs an explicit
     * [Build.VERSION.SDK_INT] guard - lint's NewApi check cannot prove the three-arg overload
     * (API 29+) is safe from a delegated value, so the two-arg path is taken below Q with an
     * SDK check. The type passed to the three-arg overload is computed by [startForegroundTypeForApi],
     * the single testable seam (locked in by StartForegroundBranchSelectionTest).
     */
    private fun startTrackingForeground() {
        val notification = createNotification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // API 26-28: the three-arg overload does not exist, the two-arg version is required.
            startForeground(NOTIFICATION_ID, notification)
            return
        }
        // API 29+: type 0 means "use the manifest-declared types" on Q..Tiramisu (no runtime
        // permission enforcement before API 34), API 34+ passes the permission-derived mask.
        startForeground(
            NOTIFICATION_ID,
            notification,
            startForegroundTypeForApi(
                sdkInt = Build.VERSION.SDK_INT,
                recordAudioGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            )
        )
    }

    private fun startTracking(sessionId: Long, mode: TrackingMode) {
        initCollectorsIfNeeded()
        // Duplicate ACTION_START for the already-active session must not stack collectors or wake locks.
        if (_trackingState.value == TrackingState.TRACKING && _currentSessionId.value == sessionId) {
            return
        }
        // Tear down any prior session resources cleanly before re-arming (crash recovery or restart).
        sessionJob?.cancel()
        sessionJob = null
        collectionJob?.cancel()
        collectionJob = null
        audioJob?.cancel()
        audioJob = null
        accelerometerCollector.stop()
        audioCollector.stop()
        sonarCollector.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null

        val activeJob = kotlinx.coroutines.SupervisorJob(serviceScope.coroutineContext[Job])
        sessionJob = activeJob
        val activeScope = CoroutineScope(serviceScope.coroutineContext + activeJob)

        val recordAudioGranted = checkSelfPermission(
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        // Sonar owns the microphone (emitter + recorder), so it cannot run without
        // RECORD_AUDIO: on the phone-tested path it produced silent reads, never left
        // calibration, and recorded degenerate stillness epochs. Fall back to the
        // accelerometer transparently instead of starting a mic capture we cannot make.
        val effectiveMode = effectiveTrackingMode(mode, recordAudioGranted)
        if (effectiveMode != mode) {
            android.util.Log.w("SleepTrackingService",
                "SONAR requested without RECORD_AUDIO; falling back to accelerometer")
        }

        _currentSessionId.value = sessionId
        _trackingState.value    = TrackingState.TRACKING
        notifyTrackingStateChanged(this)
        _currentAvgBrpm.value   = null
        _activeTrackingMode.value = effectiveMode
        _sessionUsedSonar.value = (effectiveMode == TrackingMode.SONAR)
        _audioRecordingFailed.value = false
        resetDroppedBumpAudioEvents()
        synchronized(motionSpikeLock) { recentMotionSpikes.clear() }
        lowBreathMinutesCounter.reset()
        _lowBreathRateSummary.value = null
        lastMotionEpochInsertMillis = 0L
        brpmSum       = 0
        brpmCount     = 0
        synchronized(epochBreathLock) {
            epochBrpmSum = 0.0; epochBrpmCount = 0
            epochCvSum = 0.0; epochCvCount = 0
            epochConfSum = 0.0; epochConfCount = 0
        }
        clearEpochCorroboration(sessionId)
        breathingRateEstimator.reset()
        shadowBreathingV2.reset()
        shadowCausalSmartWake.reset()
        audioDropsTotal.set(0)
        audioResetsTotal.set(0)
        rejectedAudioCounts.clear()
        activeDiagnosticSessionId = sessionId
        activeAudioSourceName = if (effectiveMode == TrackingMode.SONAR) "SONAR" else "MIC_OFF"
        pendingRawEpoch = null
        prevPrevStage   = null
        prevStage       = null
        nextAlarm       = null
        nextAlarmTimeMillis = null

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "Somn::TrackingWakeLock"
        ).apply { acquire(14 * 60 * 60 * 1000L) }

        activeScope.launch {
            alarmRepository.observeAlarms().collect { alarms ->
                if (_trackingState.value != TrackingState.TRACKING) return@collect
                val nowMillis = System.currentTimeMillis()
                val next = alarms.filter { it.isEnabled }.minByOrNull { it.nextTriggerMillis(nowMillis) }
                if (_trackingState.value != TrackingState.TRACKING) return@collect
                nextAlarm = next
                // Honors repeatDays: a weekday-only alarm must not be watched on the wrong day,
                // and mid-night alarm edits/deletes immediately update smart-wake tracking.
                nextAlarmTimeMillis = next?.nextTriggerMillis(nowMillis)
            }
        }
        activeScope.launch {
            AlarmService.isAlarmFiring.collect { firing ->
                if (firing) {
                    onExternalAlarmFired()
                }
            }
        }

        // ── Audio pipeline (mic-based events + breathing) ──────────────────────
        if (recordAudioGranted) {
            // Only start AudioCollector if NOT in sonar mode (sonar owns the mic)
            if (effectiveMode != TrackingMode.SONAR) {
                activeScope.launch {
                    // Task 14 (AUDIO-01): rebuild the classifier per-session so a mid-session
                    // preference change does not need a service restart to take effect. Read
                    // before starting collection so no buffer races the flag on session start.
                    synchronized(yamnetLock) {
                        yamnetClassifier?.close()
                        yamnetClassifier = null
                    }
                    val useYamnet = try {
                        preferencesRepository.yamnetClassificationEnabled.first()
                    } catch (e: Exception) {
                        false
                    }
                    // YAMNet model is downloaded on demand (consent-gated in Settings), not bundled.
                    // If the preference is on but the model has not been downloaded (fresh install,
                    // storage cleared), degrade to the ZCR heuristic for the session rather than
                    // failing the whole audio pipeline.
                    val yamnetModelFile = if (useYamnet && yamnetModelRepository.isDownloaded()) {
                        yamnetModelRepository.modelFile()
                    } else {
                        null
                    }
                    val micSensitivityOffset = runCatching {
                        preferencesRepository.micSensitivityOffsetDb.first()
                    }.getOrDefault(0f)
                    val placement = runCatching {
                        preferencesRepository.phonePlacement.first()
                    }.getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
                    val saveAudioClips = runCatching {
                        preferencesRepository.saveAudioClips.first()
                    }.getOrDefault(false)
                    val recordTalkAnomalyClips = runCatching {
                        preferencesRepository.recordTalkAnomalyClips.first()
                    }.getOrDefault(false)
                    val rejectCallback: (String, Int, Double, String?, Float?) -> Unit =
                        { reason, _, _, _, _ ->
                            rejectedAudioCounts.merge(reason, 1) { a, b -> a + b }
                        }
                    audioEventClassifier = if (yamnetModelFile != null) {
                        val classifier = YamnetAudioClassifier(yamnetModelFile)
                        synchronized(yamnetLock) {
                            yamnetClassifier = classifier
                        }
                        AudioEventClassifier(
                            yamnetClassifyDetailed = { pcm ->
                                val classifier = synchronized(yamnetLock) { yamnetClassifier }
                                classifier?.classifyDetailed(pcm)
                            },
                            sensitivityOffsetDb = micSensitivityOffset,
                            onRejectedEvent = rejectCallback
                        )
                    } else {
                        AudioEventClassifier(
                            sensitivityOffsetDb = micSensitivityOffset,
                            onRejectedEvent = rejectCallback
                        )
                    }

                    audioCollector.start()
                    val captureMeta = audioCollector.captureMetadata
                    activeAudioSourceName = captureMeta?.audioSourceName ?: "INIT_FAILED"
                    logSessionStartDiagnostics(
                        sessionId = sessionId,
                        placement = placement,
                        mode = effectiveMode,
                        yamnetEnabled = yamnetModelFile != null,
                        captureMeta = captureMeta,
                        saveAudioClips = saveAudioClips,
                        recordTalkAnomalyClips = recordTalkAnomalyClips
                    )
                    audioJob = activeScope.launch { audioCollector.collectLoop() }
                    activeScope.launch {
                        audioCollector.chunkFlow.collect { chunk ->
                            handleAudioChunk(chunk, sessionId)
                        }
                    }
                }
                activeScope.launch {
                    audioCollector.recordingFailed.collect {
                        android.util.Log.w("SleepTrackingService",
                            "Microphone failed to initialize - session $sessionId will have no audio events/BRPM")
                        _audioRecordingFailed.value = true
                    }
                }
            }
        } else {
            activeScope.launch {
                val placement = runCatching {
                    preferencesRepository.phonePlacement.first()
                }.getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
                val saveAudioClips = runCatching {
                    preferencesRepository.saveAudioClips.first()
                }.getOrDefault(false)
                val recordTalkAnomalyClips = runCatching {
                    preferencesRepository.recordTalkAnomalyClips.first()
                }.getOrDefault(false)
                logSessionStartDiagnostics(
                    sessionId = sessionId,
                    placement = placement,
                    mode = effectiveMode,
                    yamnetEnabled = false,
                    captureMeta = null,
                    saveAudioClips = saveAudioClips,
                    recordTalkAnomalyClips = recordTalkAnomalyClips
                )
            }
        }

        // ── Movement collection: sonar OR accelerometer ────────────────────────
        when (effectiveMode) {
            TrackingMode.SONAR -> startSonarCollection(sessionId, activeScope)
            TrackingMode.ACCELEROMETER -> startAccelerometerCollection(sessionId, activeScope)
        }
    }

    // ─── Sonar movement pipeline ───────────────────────────────────────────────

    private fun startSonarCollection(
        sessionId: Long,
        activeScope: CoroutineScope = serviceScope
    ) {
        sonarCollector.start()

        // Forward calibration state to companion so UI can observe
        activeScope.launch {
            sonarCollector.calibrationFlow.collect { state ->
                _sonarCalibrationState.value = state
            }
        }

        // Handle SNR fallback → cancel sonar epoch collector cleanly and switch to accelerometer
        activeScope.launch {
            sonarCollector.fallbackRequired.collect {
                android.util.Log.w("SleepTrackingService",
                    "${SonarCollector.EVENT_TAG_FALLBACK}: switching to accelerometer")
                collectionJob?.cancel()
                collectionJob = null
                sonarCollector.stop()
                _activeTrackingMode.value = TrackingMode.ACCELEROMETER
                _sessionUsedSonar.value = false
                startAccelerometerCollection(sessionId, activeScope)
            }
        }

        // Collect sonar epochs (null during calibration - skip those)
        collectionJob = activeScope.launch {
            sonarCollector.epochFlow.collect { sonarEpoch ->
                sonarEpoch ?: return@collect   // null = calibration window, skip

                val accelEpoch = AccelerometerCollector.EpochData(
                    timestampMillis     = sonarEpoch.timestampMillis,
                    movementMagnitude   = sonarEpoch.movementMagnitude,
                    movementVariability = sonarEpoch.movementVariability
                )
                handleEpoch(accelEpoch, sessionId)
            }
        }
    }

    // ─── Accelerometer movement pipeline ──────────────────────────────────────

    private fun startAccelerometerCollection(
        sessionId: Long,
        activeScope: CoroutineScope = serviceScope
    ) {
        accelerometerCollector.start()

        // Phone-lifted → immediate AWAKE epoch. Written raw, bypassing the stage-smoothing
        // buffer in handleEpoch() - a real lift is a strong signal, not single-epoch noise.
        //
        // SIGNIFICANT_MOTION fires per sensor sample above threshold, so sustained shaking
        // used to insert an epoch row per sample (217 rows in 101s on a Samsung).
        // Debounce lift/motion inserts to one per epoch window (F-9: also quiet during
        // the first-minute placement window) and run the smart-wake check on
        // this path too, so a motion burst inside the wake window fires early wake
        // immediately instead of waiting for the regular epoch.
        //
        // The regular 30s epoch covering this window is KEPT (P5): it carries the
        // real magnitude/variability and vector features for the calibration CSV.
        // This insert row itself stays an instantaneous marker with sentinel
        // values (magnitude floored at the 1.5 detector threshold, variability
        // 1.0, no vector features — those accumulators belong to the 30s epoch
        // and are consumed at its boundary), which is exactly the shape
        // isTerminalStopPickupLiftEpoch recognises for a stop-button pickup.
        val collectionStartMillis = System.currentTimeMillis()
        activeScope.launch {
            accelerometerCollector.liftEvents.collect { liftEvent ->
                val isLift = liftEvent.type == AccelerometerCollector.LiftEventType.PHONE_LIFTED
                val isMotion = liftEvent.type == AccelerometerCollector.LiftEventType.SIGNIFICANT_MOTION
                val isVibration = liftEvent.type == AccelerometerCollector.LiftEventType.VIBRATION_BURST
                if (!isLift && !isMotion && !isVibration) return@collect
                // 3.2: every spike source marks the audio ring buffer BEFORE any
                // debounce/epoch logic, so even a debounced repeat motion still
                // suppresses the audio it contaminated. Vibration bursts mark
                // only - they must not insert AWAKE epochs or arm the skip.
                noteMotionSpike(liftEvent.timestampMillis)
                if (isVibration) return@collect
                // F-9: lifts and motion share one insert path: placement bursts in
                // the first minute and repeats inside the debounce window insert
                // nothing, and two epochs can never share a timestamp.
                if (!liftEpochInsertDue(
                        lastMotionEpochInsertMillis,
                        liftEvent.timestampMillis,
                        collectionStartMillis
                    )
                ) {
                    return@collect
                }
                lastMotionEpochInsertMillis = liftEvent.timestampMillis
                sleepRepository.insertEpoch(
                    SleepEpoch(
                        sessionId          = sessionId,
                        timestampMillis    = liftEvent.timestampMillis,
                        stage              = SleepStage.AWAKE,
                        movementMagnitude  = liftEvent.movementMagnitude.coerceAtLeast(1.5f),
                        movementVariability = 1.0f
                    )
                )
                shadowCausalSmartWake.onEpoch(
                    timestampMillis = liftEvent.timestampMillis,
                    vecRms = null,
                    deltaThetaMaxDeg = null,
                    alarmTimeMillis = nextAlarmTimeMillis,
                    wakeWindowMinutes = nextAlarm?.wakeWindowMinutes ?: 30
                )
                checkSmartWake(SleepStage.AWAKE, liftEvent.movementMagnitude.coerceAtLeast(1.5f))
            }
        }

        collectionJob = activeScope.launch {
            accelerometerCollector.epochFlow.collect { epochData ->
                handleEpoch(epochData, sessionId)
            }
        }
    }

    // ─── Shared epoch handler ──────────────────────────────────────────────────

    internal suspend fun handleEpoch(epochData: AccelerometerCollector.EpochData, sessionId: Long) {
        val stage = classifyStage(epochData.movementMagnitude, epochData.movementVariability)
        val breathingSnapshot = synchronized(epochBreathLock) {
            val sig = if (epochBrpmCount > 0 || epochCvCount > 0) {
                dev.vic41148.somn.core.domain.usecase.EpochCorroborationSignal(
                    timestampMillis = epochData.timestampMillis,
                    breathingRateBrpm = if (epochBrpmCount > 0) (epochBrpmSum / epochBrpmCount).toFloat() else null,
                    breathingIntervalCv = if (epochCvCount > 0) (epochCvSum / epochCvCount).toFloat() else null,
                    breathingConfidence = if (epochConfCount > 0) (epochConfSum / epochConfCount).toFloat() else null
                )
            } else {
                null
            }
            epochBrpmSum = 0.0; epochBrpmCount = 0
            epochCvSum = 0.0; epochCvCount = 0
            epochConfSum = 0.0; epochConfCount = 0
            sig
        }
        if (breathingSnapshot != null) {
            recordEpochCorroboration(sessionId, breathingSnapshot)
        }
        val rawEpoch = SleepEpoch(
            sessionId           = sessionId,
            timestampMillis     = epochData.timestampMillis,
            stage               = stage,
            movementMagnitude   = epochData.movementMagnitude,
            movementVariability = epochData.movementVariability,
            vecRms              = epochData.vecRms,
            deltaThetaMaxDeg    = epochData.deltaThetaMaxDeg,
            featureVersion      = epochData.featureVersion,
            audioMarginDb       = audioEventClassifier.consumeEpochAudioMarginDb()
        )

        // Stage smoothing: the epoch before this one now has a successor, so it can be written
        // - smoothed against [prevprev, prev, current]. The current epoch stays pending until
        // its own successor arrives.
        pendingRawEpoch?.let { prevEpoch ->
            val smoothedStage = classifyStage.smoothStages(
                listOf(prevPrevStage ?: prevEpoch.stage, prevEpoch.stage, stage)
            )[1]
            sleepRepository.insertEpoch(prevEpoch.copy(stage = smoothedStage))
        }
        prevPrevStage = prevStage
        prevStage     = stage
        pendingRawEpoch = rawEpoch
        _finalEpoch.value = rawEpoch

        // Smart alarm uses the raw current stage - it is the freshest signal available (the
        // current epoch has no successor to smooth against yet, so this is what the
        // pre-smoothing code would have used anyway).
        shadowCausalSmartWake.onEpoch(
            timestampMillis = epochData.timestampMillis,
            vecRms = epochData.vecRms,
            deltaThetaMaxDeg = epochData.deltaThetaMaxDeg,
            alarmTimeMillis = nextAlarmTimeMillis,
            wakeWindowMinutes = nextAlarm?.wakeWindowMinutes ?: 30
        )
        checkSmartWake(stage, epochData.movementMagnitude)
    }

    /** Fires the early smart wake when [stage] qualifies inside the alarm's wake window. */
    private fun checkSmartWake(stage: SleepStage, movementMagnitude: Float) {
        if (!smartWakeEnabled) return
        val windowMinutes = nextAlarm?.wakeWindowMinutes ?: 30
        if (windowMinutes <= 0) return // ring only at the set time
        val alarmTime = nextAlarmTimeMillis ?: return
        if (smartAlarmUseCase.shouldWakeEarly(
                currentTimeMillis = System.currentTimeMillis(),
                alarmTimeMillis = alarmTime,
                wakeWindowMinutes = windowMinutes,
                currentStage = stage,
                movementMagnitude = movementMagnitude,
                minMovementMagnitude = smartWakeMinMagnitude
            )
        ) {
            fireSmartAlarm()
        }
    }

    // ─── Audio buffer handler ──────────────────────────────────────────────────

    /** Records one bump/vibration spike, pruning the ring buffer as it grows (3.2). */
    private fun noteMotionSpike(spikeMs: Long) {
        synchronized(motionSpikeLock) {
            recentMotionSpikes.addLast(spikeMs)
            pruneMotionSpikes(recentMotionSpikes, spikeMs)
        }
    }

    private fun motionSpikeSnapshot(): List<Long> =
        synchronized(motionSpikeLock) { recentMotionSpikes.toList() }

    private suspend fun handleAudioChunk(chunk: TimestampedAudioChunk, sessionId: Long) {
        if (chunk.droppedBeforeCount > 0) {
            audioDropsTotal.addAndGet(chunk.droppedBeforeCount)
            audioResetsTotal.incrementAndGet()
            audioEventClassifier.resetStreamingState()
            breathingRateEstimator.reset()
            shadowBreathingV2.reset()
        }
        val buffer = chunk.samples
        val result = audioEventClassifier.processBuffer(buffer, sessionId, chunk.captureTimestampMillis)
        val hasRecentMotionOrAudio = audioEventClassifier.lastBufferWasLoud ||
            overlapsMotionSpike(
                chunk.captureTimestampMillis,
                chunk.captureTimestampMillis + (buffer.size * 1000L / AudioCollector.SAMPLE_RATE),
                motionSpikeSnapshot()
            )
        shadowBreathingV2.processBuffer(buffer, masked = hasRecentMotionOrAudio)
        if (result != null) {
            var (event, rawBuffer) = result
            // 3.2: a closed event whose window overlaps a bump or buzz spike is
            // phone noise, not the sleeper - drop the event and its clip alike
            // (breathing estimation below still runs on this buffer).
            val eventEndMs = event.timestampMillis + event.durationSeconds * 1_000L
            if (overlapsMotionSpike(event.timestampMillis, eventEndMs, motionSpikeSnapshot())) {
                _droppedBumpAudioEvents.update { it + 1 }
                rejectedAudioCounts.merge("motion_spike", 1) { a, b -> a + b }
                android.util.Log.i(
                    "SleepTrackingService",
                    "Suppressed ${event.type} audio event overlapping a motion spike " +
                        "(dropped total: ${_droppedBumpAudioEvents.value})"
                )
            } else {
            // No WAV clip for any event type unless the user opted in; the event row is
            // still inserted below with clipPath = null so counts, timeline and stats
            // work identically. TALK/ANOMALY additionally need their own opt-in.
            val saveAudioClips = runCatching {
                preferencesRepository.saveAudioClips.first()
            }.getOrDefault(false)
            val saveTalkAnomalyClips = runCatching {
                preferencesRepository.recordTalkAnomalyClips.first()
            }.getOrDefault(false)
            val yamnetActive = synchronized(yamnetLock) { yamnetClassifier != null }
            val shouldSaveClip = shouldPersistAudioClip(
                type = event.type,
                saveAudioClips = saveAudioClips,
                recordTalkAnomalyClips = saveTalkAnomalyClips,
                hasSpeechVeto = event.hasSpeechVeto,
                yamnetInferenceFailed = event.yamnetInferenceFailed,
                yamnetActive = yamnetActive
            )
            // Direct speech veto / failed inference suppressed this clip: count it
            // in the rejected-audio diagnostics. The metadata row below is untouched
            // (inserted with a null clipPath either way).
            if (
                !shouldSaveClip && saveAudioClips && !saveTalkAnomalyClips && yamnetActive &&
                event.type != AudioEventType.TALK && event.type != AudioEventType.ANOMALY
            ) {
                if (event.hasSpeechVeto) {
                    rejectedAudioCounts.merge("yamnet_speech_veto", 1) { a, b -> a + b }
                } else if (event.yamnetInferenceFailed) {
                    rejectedAudioCounts.merge("yamnet_inference_failed", 1) { a, b -> a + b }
                }
            }
            val clipPath = if (shouldSaveClip) {
                val clipDirName = when (event.type) {
                    dev.vic41148.somn.core.domain.model.AudioEventType.TALK -> "sleep_talk"
                    dev.vic41148.somn.core.domain.model.AudioEventType.SNORE -> "sleep_snore"
                    dev.vic41148.somn.core.domain.model.AudioEventType.COUGH -> "sleep_cough"
                    else -> "sleep_events"
                }
                val dir = java.io.File(filesDir, clipDirName)
                if (!dir.exists()) dir.mkdirs()
                audioClipStore.writeClip(
                    dir,
                    "${event.type.name.lowercase()}_${sessionId}_${event.timestampMillis}.wav",
                    encodeWavBytes(rawBuffer, AudioCollector.SAMPLE_RATE)
                ).absolutePath
            } else {
                null
            }
            val isMusicActive = runCatching {
                (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.isMusicActive == true
            }.getOrDefault(false)
            val syllabicScore = dev.vic41148.somn.core.audio.ExternalAudioDetector
                .computeSyllabicModulationIndex(rawBuffer, AudioCollector.SAMPLE_RATE)
            val currentStage = pendingRawEpoch?.stage ?: prevStage
            val excludedFromStats = dev.vic41148.somn.core.domain.usecase.SignalQualityUseCase
                .shouldExcludeAudioEventFromStats(
                    event = event,
                    midpointStage = currentStage,
                    isExternalMusicActive = isMusicActive,
                    syllabicModulationScore = syllabicScore
                )
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                event = event.copy(clipPath = clipPath, excludedFromStats = excludedFromStats)
                sleepRepository.insertAudioEvent(event)
            }
            activeDiagnosticSessionId?.let { diagSessionId ->
                runCatching {
                    SensingDiagnosticLogStore.append(
                        context = applicationContext,
                        sessionId = diagSessionId,
                        eventType = "audio_event",
                        fields = buildAudioEventDiagnosticFields(
                            event = event,
                            clipSaved = clipPath != null,
                            excludedFromStats = excludedFromStats
                        )
                    )
                }
            }
            if (
                !event.excludedFromStats &&
                event.type == dev.vic41148.somn.core.domain.model.AudioEventType.SNORE &&
                snoreNudgeEnabled
            ) {
                snoringNudgeController.nudge()
            }
            }
        }

        val estimate = breathingRateEstimator.estimateDetailed(buffer)
        if (estimate != null) {
            val brpm = estimate.brpm
            brpmSum   += brpm
            brpmCount++
            synchronized(epochBreathLock) {
                epochBrpmSum += brpm
                epochBrpmCount++
                estimate.intervalCv?.let {
                    epochCvSum += it
                    epochCvCount++
                }
                epochConfSum += estimate.confidence
                epochConfCount++
            }
            _currentAvgBrpm.value = brpmSum.toFloat() / brpmCount
            android.util.Log.i(
                "SleepTrackingService",
                "BRPM: $brpm (conf=${"%.2f".format(estimate.confidence)}, " +
                    "cv=${estimate.intervalCv?.let { "%.2f".format(it) } ?: "n/a"}) / avg=${_currentAvgBrpm.value}"
            )
            // D4: an unvalidated audio estimate under 8 bpm no longer wakes the user.
            // Count the minute for Morning Review and say so there in the morning.
            lowBreathMinutesCounter.record(brpm, System.currentTimeMillis())
            _currentSessionId.value?.let { id ->
                _lowBreathRateSummary.value =
                    LowBreathRateSummary(id, lowBreathMinutesCounter.minutes)
            }
        }
    }

    // ─── Alarm helpers ─────────────────────────────────────────────────────────

    private fun fireSmartAlarm() {
        if (_trackingState.value != TrackingState.TRACKING) return
        val alarm = nextAlarm ?: return
        val scheduledTriggerMillis = nextAlarmTimeMillis ?: alarm.nextTriggerMillis()
        nextAlarmTimeMillis = null
        nextAlarm = null
        AlarmReceiver.cancelAlarm(this, alarm.id)
        val si = Intent(this, AlarmService::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_ALARM_ID,       alarm.id)
            putExtra(AlarmReceiver.EXTRA_ALARM_LABEL,    withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.smart_wake_early))
            putExtra(AlarmReceiver.EXTRA_VIBRATION,      alarm.vibrationEnabled)
            putExtra(AlarmReceiver.EXTRA_GRADUAL_SECONDS, alarm.gradualVolumeSeconds)
            putExtra(AlarmReceiver.EXTRA_CAPTCHA_TYPE,   alarm.captchaType.name)
            putExtra(AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, alarm.wakeWindowMinutes)
            putExtra(AlarmReceiver.EXTRA_SOUND_URI, alarm.soundUri)
            putExtra(AlarmReceiver.EXTRA_SCHEDULED_TRIGGER_MILLIS, scheduledTriggerMillis)
            putExtra(AlarmReceiver.EXTRA_FIRED_BY_SMART_WAKE, true)
        }
        stopAndFinalizeForAlarm(startedBySmartWake = true)
        startForegroundService(si)
    }

    /**
     * Stops active tracking cleanly when a regular or snoozed alarm fires, so subsequent
     * epochs can never re-trigger smart wake after the user snoozes or dismisses.
     */
    internal fun onExternalAlarmFired() {
        if (_trackingState.value != TrackingState.TRACKING) return
        nextAlarmTimeMillis = null
        nextAlarm = null
        stopAndFinalizeForAlarm(startedBySmartWake = false)
    }

    @Synchronized
    private fun stopAndFinalizeForAlarm(startedBySmartWake: Boolean) {
        if (_trackingState.value != TrackingState.TRACKING) return
        val sessionId = _currentSessionId.value
        val avgBrpm = _currentAvgBrpm.value
        val finalEpoch = _finalEpoch.value
        stopTracking(flushFinalEpochHere = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // Disk marker first (based on DevonHope/somn): if the process dies during
                // finalization below, the ViewModel recovery scores this as a normal
                // alarm-ended night instead of an interrupted partial.
                sessionId?.let { id ->
                    runCatching {
                        AlarmEndedSessionStore.save(
                            applicationContext,
                            AlarmEndedSession(
                                sessionId = id,
                                startedBySmartWake = startedBySmartWake,
                                endedAtMillis = System.currentTimeMillis(),
                                avgBrpm = avgBrpm
                            )
                        )
                    }.onFailure {
                        android.util.Log.e("SleepTrackingService", "Failed to save alarm-ended marker", it)
                    }
                }
                finalizeSessionAfterStop(sessionId, avgBrpm, finalEpoch)
                sessionId?.let { id ->
                    runCatching { AlarmEndedSessionStore.clear(applicationContext, id) }
                }
            } catch (e: Exception) {
                android.util.Log.e("SleepTrackingService", "Failed to finalize on alarm fire", e)
            } finally {
                stopSelf()
            }
        }
    }

    // ─── WAV helper ────────────────────────────────────────────────────────────

    private fun encodeWavBytes(data: ShortArray, sampleRate: Int): ByteArray {
        val channels      = 1
        val byteRate      = 16 * sampleRate * channels / 8
        val totalDataLen  = data.size * 2
        val totalAudioLen = totalDataLen + 36
        val out = java.io.ByteArrayOutputStream(44 + totalDataLen)
        val h = ByteArray(44)
            h[0]='R'.code.toByte(); h[1]='I'.code.toByte(); h[2]='F'.code.toByte(); h[3]='F'.code.toByte()
            h[4]=(totalAudioLen and 0xff).toByte(); h[5]=((totalAudioLen shr 8) and 0xff).toByte()
            h[6]=((totalAudioLen shr 16) and 0xff).toByte(); h[7]=((totalAudioLen shr 24) and 0xff).toByte()
            h[8]='W'.code.toByte(); h[9]='A'.code.toByte(); h[10]='V'.code.toByte(); h[11]='E'.code.toByte()
            h[12]='f'.code.toByte(); h[13]='m'.code.toByte(); h[14]='t'.code.toByte(); h[15]=' '.code.toByte()
            h[16]=16; h[17]=0; h[18]=0; h[19]=0; h[20]=1; h[21]=0
            h[22]=channels.toByte(); h[23]=0
            h[24]=(sampleRate and 0xff).toByte(); h[25]=((sampleRate shr 8) and 0xff).toByte()
            h[26]=((sampleRate shr 16) and 0xff).toByte(); h[27]=((sampleRate shr 24) and 0xff).toByte()
            h[28]=(byteRate and 0xff).toByte(); h[29]=((byteRate shr 8) and 0xff).toByte()
            h[30]=((byteRate shr 16) and 0xff).toByte(); h[31]=((byteRate shr 24) and 0xff).toByte()
            h[32]=(2*channels).toByte(); h[33]=0; h[34]=16; h[35]=0
            h[36]='d'.code.toByte(); h[37]='a'.code.toByte(); h[38]='t'.code.toByte(); h[39]='a'.code.toByte()
            h[40]=(totalDataLen and 0xff).toByte(); h[41]=((totalDataLen shr 8) and 0xff).toByte()
            h[42]=((totalDataLen shr 16) and 0xff).toByte(); h[43]=((totalDataLen shr 24) and 0xff).toByte()
            out.write(h)
            val bb = java.nio.ByteBuffer.allocate(data.size * 2)
            bb.order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.asShortBuffer().put(data)
            out.write(bb.array())
            return out.toByteArray()
    }

    // ─── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * Stops all collectors and releases tracking state.
     *
     * @param flushFinalEpochHere whether this caller flushes the held-back final epoch itself.
     *   The ViewModel's user-stop path sets this false and writes the epoch itself (deterministic
     *   ordering before it reads the epoch list back), fireSmartAlarm/onDestroy set it true and
     *   flush asynchronously on the service scope. Never runBlocking on the main thread here -
     *   that wedged Room's executors during teardown and hung every later query.
     */
    private fun stopTracking(flushFinalEpochHere: Boolean = true) {
        // The held-back final epoch has no successor, so per smoothStages() semantics it is
        // written unsmoothed. The ViewModel path writes it synchronously in its own coroutine
        // (which guarantees it lands before the epoch list is read back), the service paths
        // flush asynchronously as best-effort.
        if (flushFinalEpochHere) {
            _finalEpoch.value?.let { last ->
                _finalEpoch.value = null
                serviceScope.launch {
                    try {
                        sleepRepository.insertEpoch(last)
                    } catch (e: Exception) {
                        android.util.Log.e("SleepTrackingService", "Failed to flush final epoch", e)
                    }
                }
            }
        }
        val wakeSummary = shadowCausalSmartWake.summary()
        val breathingV2Summary = shadowBreathingV2.sessionSummary()
        val gapSnapshot = if (::accelerometerCollector.isInitialized) {
            accelerometerCollector.consumeGapDiagnosticsSnapshot()
        } else {
            null
        }
        val diagSessionId = activeDiagnosticSessionId
        activeDiagnosticSessionId = null
        if (diagSessionId != null) {
            runCatching {
                val yamnetActive = synchronized(yamnetLock) { yamnetClassifier != null }
                val yamnetDropped = synchronized(yamnetLock) { yamnetClassifier?.droppedWindowCount } ?: 0
                SensingDiagnosticLogStore.append(
                    context = applicationContext,
                    sessionId = diagSessionId,
                    eventType = "audio_summary",
                    fields = buildAudioSummaryDiagnosticFields(
                        audioSource = activeAudioSourceName,
                        audioDropsTotal = audioDropsTotal.get(),
                        audioResetsTotal = audioResetsTotal.get(),
                        yamnetEnabled = yamnetActive,
                        yamnetDroppedWindows = yamnetDropped,
                        rejectedCounts = rejectedAudioCounts.toMap()
                    )
                )
                gapSnapshot?.let { snap ->
                    SensingDiagnosticLogStore.append(
                        context = applicationContext,
                        sessionId = diagSessionId,
                        eventType = "sensor_gap",
                        fields = snap.toDiagnosticFields()
                    )
                }
                SensingDiagnosticLogStore.append(
                    context = applicationContext,
                    sessionId = diagSessionId,
                    eventType = "shadow_breathing_v2",
                    fields = breathingV2Summary.toDiagnosticFields()
                )
                SensingDiagnosticLogStore.append(
                    context = applicationContext,
                    sessionId = diagSessionId,
                    eventType = "shadow_smart_wake",
                    fields = mapOf(
                        "epochs_seen" to wakeSummary.epochsSeen,
                        "settled_at_ms" to wakeSummary.settledAtMillis,
                        "ready_at_ms" to wakeSummary.readyAtMillis,
                        "ready_epochs" to wakeSummary.readyEpochs,
                        "epochs_fired_2of4" to wakeSummary.epochsFired2of4,
                        "epochs_fired_6of8" to wakeSummary.epochsFired6of8,
                        "wake_window_epochs" to wakeSummary.wakeWindowEpochs,
                        "first_window_fire_2of4_ms" to wakeSummary.firstWindowFire2of4Millis,
                        "first_window_fire_6of8_ms" to wakeSummary.firstWindowFire6of8Millis,
                        "window_fires_2of4" to wakeSummary.windowFires2of4,
                        "window_fires_6of8" to wakeSummary.windowFires6of8
                    )
                )
            }
        }
        _trackingState.value = TrackingState.IDLE
        sessionJob?.cancel()
        sessionJob = null
        collectionJob?.cancel()
        audioJob?.cancel()
        pendingRawEpoch = null
        prevPrevStage   = null
        prevStage       = null
        nextAlarm       = null
        nextAlarmTimeMillis = null
        accelerometerCollector.stop()
        audioCollector.stop()
        sonarCollector.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        notifyTrackingStateChanged(this)
        _currentSessionId.value = null
        _currentAvgBrpm.value = null
        _sonarCalibrationState.value = SonarCollector.SonarCalibrationState.IDLE
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.tracking_channel), NotificationManager.IMPORTANCE_LOW
        ).apply { description = withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.tracking_channel_description); setShowBadge(false) }
        // Breathing-rate alerts are time-sensitive and sound-bearing, so they get a dedicated
        // high-importance channel - posting them on IMPORTANCE_LOW would mute the sound/heads-up
        // no matter what priority the builder requests (the channel wins).
        val alertChannel = NotificationChannel(
            ALERT_CHANNEL_ID, withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.alerts_channel), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.alerts_channel_description)
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
        manager.createNotificationChannel(alertChannel)
    }

    private fun createNotification(): Notification {
        // Tap-through: the notification opens MainActivity (via the launcher intent so this
        // feature module never imports app classes) with EXTRA_OPEN_TRACKING set, and the
        // NavGraph navigates to the tracking screen. CLEAR_TOP brings an existing task forward
        // instead of stacking a second activity.
        val openTrackingIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TRACKING, true)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            openTrackingIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // A foreground-service notification that cannot stop the work it advertises strands the
        // user until the timer runs out - expose the STOP action the service already handles.
        val stopIntent = android.content.Intent(this, SleepTrackingService::class.java).apply {
            action = ACTION_STOP
            putExtra(EXTRA_FINALIZE_ON_STOP, true)
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            NOTIFICATION_ID + 1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.tracking_active))
            .setContentText(withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.tracking_active_message))
            .setSmallIcon(dev.vic41148.somn.core.ui.R.drawable.ic_somn_notification)
            .setOngoing(true).setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, withAppLocale().getString(dev.vic41148.somn.feature.tracking.R.string.stop), stopPendingIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Finalizes a session stopped via the notification action. This mirrors the ViewModel's
     * stop path so a notification STOP doesn't leave an orphaned isCompleted=0 session (F15).
     * Runs best-effort on a background scope; the service has already left the foreground.
     */
    private suspend fun finalizeSessionAfterStop(
        sessionId: Long?,
        avgBrpm: Float?,
        finalEpoch: SleepEpoch?
    ) {
        val id = sessionId ?: return
        val session = sleepRepository.getSession(id)?.takeIf { !it.isCompleted } ?: return

        if (finalEpoch != null) {
            sleepRepository.insertEpoch(finalEpoch)
            _finalEpoch.value = null
        }

        val rawEpochs = sleepRepository.getEpochs(session.id)
        val audioEvents = sleepRepository.getAudioEvents(session.id)
        val placement = runCatching { preferencesRepository.phonePlacement.first() }
            .getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
        val mode = if (_sessionUsedSonar.value) TrackingMode.SONAR else TrackingMode.ACCELEROMETER
        val epochs = finalizeEpochsAdaptively(
            sessionId = session.id,
            epochs = rawEpochs,
            sleepRepository = sleepRepository,
            mode = mode,
            placement = placement,
            audioEvents = audioEvents,
            breathingCorroboration = consumeEpochCorroboration(session.id),
            diagnosticContext = applicationContext
        )
        val now = System.currentTimeMillis()
        val profile = userProfileRepository.getProfile()
        val cyclePhase = userProfileRepository.getCurrentCyclePhase()
        val targetSleepMinutes = ((profile?.targetSleepHours ?: 8.0f) * 60).toInt()
        val oversleepThresholdMinutes = preferencesRepository.oversleepThresholdMinutes.first()

        val completedSession = buildCompletedSession(
            session = session,
            epochs = epochs,
            coughCount = audioEvents.count {
                it.type == dev.vic41148.somn.core.domain.model.AudioEventType.COUGH && !it.excludedFromStats
            },
            endTimeMillis = now,
            avgBrpm = avgBrpm,
            isPartial = false,
            targetSleepMinutes = targetSleepMinutes,
            oversleepThresholdMinutes = oversleepThresholdMinutes
        )

        // Accidental start/stop taps measure nothing: delete the abandoned row
        // instead of completing a 0-minute session (mirrors the ViewModel stop).
        if (dev.vic41148.somn.feature.tracking.isDiscardableShortSession(epochs, completedSession)) {
            sleepRepository.deleteSession(completedSession)
            return
        }

        val score = if (
            dev.vic41148.somn.core.domain.usecase.shouldComputeOvernightScore(
                completedSession,
                epochs,
                mode,
                placement
            )
        ) {
            val bedtimeVariance = dev.vic41148.somn.core.domain.usecase.bedtimeVarianceMinutes(
                sessions = runCatching { sleepRepository.getRecentMainSleepSessions(14) }
                    .getOrDefault(emptyList()),
                currentSession = completedSession
            )
            dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase()
                .scoreForSession(
                    session = completedSession,
                    profile = profile,
                    efficiencyAndStagesEstimated = dev.vic41148.somn.core.domain.usecase.scoreIncludesEfficiencyAndStages(
                        completedSession,
                        epochs,
                        mode,
                        placement
                    ),
                    cyclePhase = cyclePhase,
                    averageBedtimeVarianceMinutes = bedtimeVariance
                )
        } else {
            0
        }
        sleepRepository.completeSession(completedSession.copy(sleepScore = score))

        // PR 2: notification-stop nights take the same single sync path as the ViewModel
        // stop (this path previously never reached Health Connect at all). A background
        // stop may be unable to read Health Connect; the foreground pass retries then.
        try {
            healthConnectSync.syncSession(completedSession.id)
        } catch (e: Exception) {
            android.util.Log.e("SleepTrackingService", "Failed to sync to Health Connect", e)
        }

        try {
            dev.vic41148.somn.core.data.backup.NasSyncWorker.enqueue(
                context = applicationContext,
                policy = androidx.work.ExistingWorkPolicy.KEEP
            )
        } catch (e: Exception) {
            android.util.Log.e("SleepTrackingService", "Failed to enqueue NAS sync after notification stop", e)
        }
    }

    private fun logSessionStartDiagnostics(
        sessionId: Long,
        placement: dev.vic41148.somn.core.domain.model.PhonePlacement,
        mode: TrackingMode,
        yamnetEnabled: Boolean,
        captureMeta: dev.vic41148.somn.core.audio.AudioCaptureMetadata?,
        saveAudioClips: Boolean,
        recordTalkAnomalyClips: Boolean
    ) {
        runCatching {
            val appVersion = runCatching {
                val info = packageManager.getPackageInfo(packageName, 0)
                "${info.versionName} (${info.versionCode})"
            }.getOrDefault("unknown")
            SensingDiagnosticLogStore.append(
                context = applicationContext,
                sessionId = sessionId,
                eventType = "session_start",
                fields = mapOf(
                    "mode" to mode.name,
                    "placement" to placement.name,
                    "yamnet_enabled" to yamnetEnabled,
                    "save_audio_clips" to saveAudioClips,
                    "record_talk_anomaly_clips" to recordTalkAnomalyClips,
                    "audio_source" to (captureMeta?.audioSourceName ?: activeAudioSourceName),
                    "audio_source_fallback" to (captureMeta?.usedFallback ?: false),
                    "agc_available" to (captureMeta?.agcAvailable ?: false),
                    "agc_disabled" to (captureMeta?.agcDisabled ?: false),
                    "ns_available" to (captureMeta?.nsAvailable ?: false),
                    "ns_disabled" to (captureMeta?.nsDisabled ?: false),
                    "device_model" to android.os.Build.MODEL,
                    "sdk_int" to android.os.Build.VERSION.SDK_INT,
                    "build_display" to android.os.Build.DISPLAY,
                    "app_version" to appVersion
                )
            )
        }
    }

    override fun onDestroy() {
        // When the stop came via ACTION_STOP, the ViewModel owns the final-epoch flush - flushing
        // here too would clear finalEpoch and async-write while the ViewModel is mid-suspend,
        // reintroducing the race this fix eliminates. When the service is destroyed without an
        // ACTION_STOP (e.g. system-initiated), flush as best-effort like the old code did.
        stopTracking(flushFinalEpochHere = !stopViaActionStop)
        serviceScope.cancel()
        synchronized(yamnetLock) {
            yamnetClassifier?.close()
            yamnetClassifier = null
        }
        super.onDestroy()
    }
}

enum class TrackingState { IDLE, TRACKING, PAUSED }

/**
 * Computes the foreground-service type mask to pass to `startForeground(id, notification, type)`
 * on Android 14+ (the three-arg overload).
 *
 * Android 14+ (targetSdk 34+) enforces the mask at startForeground() time: claiming "microphone"
 * requires RECORD_AUDIO - if a claimed type's permission is not held, the system throws
 * SecurityException. When RECORD_AUDIO is not held, it falls back to the permission-free
 * "specialUse" type (declared in the manifest), so the service can still start - audio stays off
 * because [SleepTrackingService] gates mic collection on RECORD_AUDIO separately.
 *
 * "health" is deliberately not claimed: Somn uses the raw accelerometer, which needs no runtime
 * permission, and the app does not declare BODY_SENSORS.
 *
 * @return [ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE] when RECORD_AUDIO is granted, otherwise
 *   [ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE].
 */
internal fun foregroundServiceTypeMask(recordAudioGranted: Boolean): Int =
    if (recordAudioGranted) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    } else {
        // No mic permission held (user denied or revoked) - specialUse is the one declared
        // type that needs no runtime permission, so use it rather than crashing.
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    }

/**
 * Sentinel returned by [startForegroundTypeForApi] on API 26-28: the three-arg
 * [android.app.Service.startForeground] overload does not exist before API 29, so the two-arg
 * overload must be used.
 */
internal const val START_FOREGROUND_TWO_ARG = -1

/**
 * Computes the type to pass to the three-arg [android.app.Service.startForeground] overload on
 * API 29+ - the single testable seam behind [SleepTrackingService.startTrackingForeground]'s
 * SDK-conditional branch selection (locked in by StartForegroundBranchSelectionTest). The
 * two-arg-vs-three-arg overload dispatch itself is guarded by [Build.VERSION.SDK_INT] at the
 * call site, because lint's NewApi check requires an explicit SDK guard on the three-arg call.
 *
 *  - API 26-28 (below Q): returns [START_FOREGROUND_TWO_ARG] - the two-arg overload must be used.
 *    The call site dispatches the two-arg path via its own SDK_INT guard (lint's NewApi check
 *    requires it), so this branch is deliberately redundant - kept so the full decision table
 *    stays locked in by StartForegroundBranchSelectionTest. Do not remove it as "dead".
 *  - API 29-33 (Q..Tiramisu): returns 0, meaning "use the manifest-declared types". FGS types had
 *    no runtime-permission enforcement before API 34, so this can never throw for the type.
 *  - API 34+ (UpsideDownCake): returns the permission-derived mask from [foregroundServiceTypeMask]
 *    - only claiming types whose runtime permission is actually held, falling back to the
 *    permission-free "specialUse" type when none are granted.
 *
 * Android 14+ (targetSdk 34+) enforces the mask at startForeground() time: the two-arg overload
 * throws MissingForegroundServiceTypeException when the manifest declares multiple types, and the
 * three-arg overload throws SecurityException when a claimed type's runtime permission is not held
 * ("microphone" requires RECORD_AUDIO). The service must never assume the permission - it must
 * only ever claim the types it can prove it holds, falling back to the permission-free
 * "specialUse" type when it is not granted.
 */
/**
 * Resolves the mode a session actually runs in. Sonar owns the microphone (19kHz emitter
 * plus recorder), so without RECORD_AUDIO it cannot capture anything: it used to start
 * anyway, sit in calibration forever on silent reads, and record degenerate stillness
 * epochs. The accelerometer needs no permission, so that is the fallback. Extracted as a
 * pure seam (same pattern as [foregroundServiceTypeMask]) so the decision is unit-testable
 * without a device or Robolectric.
 */
/**
 * Whether a significant-motion event may insert its immediate AWAKE epoch: at most one per
 * [MOTION_EPOCH_DEBOUNCE_MS] window. Without the debounce every above-threshold sensor
 * sample inserted a row (hundreds during one shake). Pure seam, unit-tested like the others.
 */
internal fun motionEpochDue(lastInsertMillis: Long, nowMillis: Long): Boolean =
    nowMillis - lastInsertMillis >= SleepTrackingService.MOTION_EPOCH_DEBOUNCE_MS

/**
 * Whether a lift/motion event may insert its immediate AWAKE epoch (F-9): suppressed
 * during the placement window ([SleepTrackingService.LIFT_PLACEMENT_QUIET_MS] after
 * tracking start, when putting the phone down bursts lift events), debounced to one
 * per epoch window like significant motion, and never at a duplicate timestamp.
 * Pure seam, unit-tested like the others.
 */
internal fun liftEpochInsertDue(
    lastInsertMillis: Long,
    nowMillis: Long,
    trackingStartMillis: Long
): Boolean =
    nowMillis - trackingStartMillis >= SleepTrackingService.LIFT_PLACEMENT_QUIET_MS &&
        nowMillis != lastInsertMillis &&
        motionEpochDue(lastInsertMillis, nowMillis)

/** How long bump/vibration spikes stay matchable against closing audio events (3.2). */
internal const val MOTION_SPIKE_MAX_AGE_MS = 120_000L

/** Ring-buffer cap so a shaking phone cannot grow the spike list without bound. */
internal const val MOTION_SPIKE_MAX_COUNT = 128

/**
 * Drops spikes older than [MOTION_SPIKE_MAX_AGE_MS] relative to [nowMs] and caps
 * the buffer at [MOTION_SPIKE_MAX_COUNT], oldest first. Audio events close within
 * seconds of starting, so two minutes of slack is generous headroom, not a leak.
 * Pure seam (called under the service's spike lock), unit-tested like the others.
 */
internal fun pruneMotionSpikes(
    spikes: ArrayDeque<Long>,
    nowMs: Long,
    maxAgeMs: Long = MOTION_SPIKE_MAX_AGE_MS,
    maxCount: Int = MOTION_SPIKE_MAX_COUNT
) {
    while (spikes.isNotEmpty() && nowMs - spikes.first() > maxAgeMs) spikes.removeFirst()
    while (spikes.size > maxCount) spikes.removeFirst()
}

/**
 * Whether an audio event may persist a WAV clip at all. The master opt-in gates
 * every [AudioEventType]; TALK/ANOMALY additionally require their own opt-in.
 *
 * Direct speech veto: when clips are on, talk/anomaly clips are off, and YAMNet is
 * active, a non-talk event is still suppressed if any window carried speech at or
 * above the speech-veto threshold (exposed as `hasSpeechVeto` on the emitted event),
 * or if YAMNet inference failed for the event (fail-closed - an uninspected event
 * must not leak room speech into a clip).
 * When talk/anomaly clips are explicitly opted in, neither veto applies. Pure seam,
 * unit-tested over every type.
 */
internal fun shouldPersistAudioClip(
    type: AudioEventType,
    saveAudioClips: Boolean,
    recordTalkAnomalyClips: Boolean,
    hasSpeechVeto: Boolean = false,
    yamnetInferenceFailed: Boolean = false,
    yamnetActive: Boolean = false
): Boolean {
    if (!saveAudioClips) return false
    return when (type) {
        AudioEventType.TALK, AudioEventType.ANOMALY -> recordTalkAnomalyClips
        else -> !(
            !recordTalkAnomalyClips && yamnetActive &&
                (hasSpeechVeto || yamnetInferenceFailed)
            )
    }
}

internal fun buildAudioEventDiagnosticFields(
    event: dev.vic41148.somn.core.domain.model.AudioEvent,
    clipSaved: Boolean,
    excludedFromStats: Boolean
): Map<String, Any?> = mapOf(
    "event_ts_ms" to event.timestampMillis,
    "type" to event.type.name,
    "duration_s" to event.durationSeconds,
    "intensity_db" to event.intensityDecibels,
    "raw_label" to event.rawLabel,
    "confidence" to event.confidence,
    "snore_probability" to event.snoreProbability,
    "max_speech_prob" to event.maxSpeechFamilyProbability,
    "speech_veto" to event.hasSpeechVeto,
    "yamnet_failed" to event.yamnetInferenceFailed,
    "clip_saved" to clipSaved,
    "excluded_from_stats" to excludedFromStats
)

internal fun buildAudioSummaryDiagnosticFields(
    audioSource: String,
    audioDropsTotal: Int,
    audioResetsTotal: Int,
    yamnetEnabled: Boolean,
    yamnetDroppedWindows: Int,
    rejectedCounts: Map<String, Int>
): Map<String, Any?> = mapOf(
    "audio_source" to audioSource,
    "audio_drops_total" to audioDropsTotal,
    "audio_resets_total" to audioResetsTotal,
    "yamnet_enabled" to yamnetEnabled,
    "yamnet_dropped_windows" to yamnetDroppedWindows,
    "yamnet_speech_veto_count" to (rejectedCounts["yamnet_speech_veto"] ?: 0),
    "yamnet_inference_failed_count" to (rejectedCounts["yamnet_inference_failed"] ?: 0),
    "rejected_counts" to rejectedCounts
)

internal fun effectiveTrackingMode(
    requested: TrackingMode,
    recordAudioGranted: Boolean
): TrackingMode =
    // F-30: Sonar UI is disabled until hardware calibration; never run it
    // secretly behind an Accelerometer-labelled Settings screen.
    if (!dev.vic41148.somn.core.domain.model.SONAR_FEATURE_ENABLED) {
        TrackingMode.ACCELEROMETER
    } else if (requested == TrackingMode.SONAR && !recordAudioGranted) {
        TrackingMode.ACCELEROMETER
    } else {
        requested
    }

internal fun startForegroundTypeForApi(
    sdkInt: Int,
    recordAudioGranted: Boolean
): Int = when {
    sdkInt < Build.VERSION_CODES.Q -> START_FOREGROUND_TWO_ARG
    sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> 0
    else -> foregroundServiceTypeMask(recordAudioGranted)
}
