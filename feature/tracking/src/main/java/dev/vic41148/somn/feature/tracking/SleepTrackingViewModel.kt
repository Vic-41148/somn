package dev.vic41148.somn.feature.tracking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.LifeStage
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepScore
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.model.notableSoundsCount
import dev.vic41148.somn.core.domain.usecase.ActivityDeviation
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.DiaryBuildResult
import dev.vic41148.somn.core.domain.usecase.DiarySessionUseCase
import dev.vic41148.somn.core.domain.usecase.DiaryValidationError
import dev.vic41148.somn.core.domain.usecase.LUTEAL_EXTRA_MINUTES
import dev.vic41148.somn.core.domain.usecase.PostpartumFragmentationUseCase
import dev.vic41148.somn.core.domain.usecase.VitalsDeviation
import dev.vic41148.somn.core.domain.usecase.countsAsPrimaryNight
import dev.vic41148.somn.core.domain.usecase.hasEstimatedStages
import dev.vic41148.somn.core.domain.usecase.scoreIncludesEfficiencyAndStages
import dev.vic41148.somn.core.domain.usecase.shouldComputeOvernightScore
import dev.vic41148.somn.core.domain.usecase.vitalsDeviation
import dev.vic41148.somn.core.domain.usecase.lutealCoaching
import dev.vic41148.somn.core.domain.usecase.refinePhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import dev.vic41148.somn.core.notifications.DeepSleepAlertNotifier
import dev.vic41148.somn.core.notifications.HormonalPhaseNotifier
import dev.vic41148.somn.core.notifications.PPDRiskNotifier
import dev.vic41148.somn.feature.tracking.service.AlarmEndedSession
import dev.vic41148.somn.feature.tracking.service.AlarmEndedSessionStore
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import dev.vic41148.somn.feature.tracking.service.TrackingState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SleepTrackingViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext
    private val appContext: android.content.Context,
    private val sleepRepository: SleepRepository,
    private val userProfileRepository: UserProfileRepository,
    private val preferencesRepository: SomnPreferencesRepository,
    private val healthConnectRepository: HealthConnectRepository,
    private val healthConnectSync: HealthConnectSync,
    private val alarmRepository: AlarmRepository,
    private val calculateScore: CalculateSleepScoreUseCase,
    private val classifyStage: ClassifySleepStageUseCase,
    private val fragmentationUseCase: PostpartumFragmentationUseCase,
    private val deepSleepAlertNotifier: DeepSleepAlertNotifier,
    private val hormonalPhaseNotifier: HormonalPhaseNotifier,
    private val ppdRiskNotifier: PPDRiskNotifier
) : ViewModel() {

    val trackingState: StateFlow<TrackingState> = SleepTrackingService.trackingState
    val sonarCalibrationState = SleepTrackingService.sonarCalibrationState
    val activeTrackingMode    = SleepTrackingService.activeTrackingMode
    val audioRecordingFailed  = SleepTrackingService.audioRecordingFailed
    val lowBreathRateSummary  = SleepTrackingService.lowBreathRateSummary
    val lowMovementSignalSessionId = SleepTrackingService.lowMovementSignalSessionId
    val trackingMode: StateFlow<TrackingMode> = preferencesRepository.trackingMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TrackingMode.ACCELEROMETER)
    val phonePlacement: StateFlow<PhonePlacement> = preferencesRepository.phonePlacement
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PhonePlacement.MATTRESS)

    /** 4.12 F14: personal sleep target in minutes (profile goal, 8h fallback). */
    val targetSleepMinutes: StateFlow<Int> = userProfileRepository.observeProfile()
        .map { ((it?.targetSleepHours ?: 8.0f) * 60).toInt() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 480)

    private val _lastSession = MutableStateFlow<SleepSession?>(null)
    val lastSession: StateFlow<SleepSession?> = _lastSession.asStateFlow()

    private val _lastScore = MutableStateFlow<SleepScore?>(null)
    val lastScore: StateFlow<SleepScore?> = _lastScore.asStateFlow()

    private val _epochs = MutableStateFlow<List<SleepEpoch>>(emptyList())
    val epochs: StateFlow<List<SleepEpoch>> = _epochs.asStateFlow()

    private val _audioEvents = MutableStateFlow<List<AudioEvent>>(emptyList())
    val audioEvents: StateFlow<List<AudioEvent>> = _audioEvents.asStateFlow()

    /** Live-epoch collector owned by the screen showing the tracking UI. */
    private var epochObservationJob: Job? = null
    private var observedEpochSessionId: Long? = null
    @Volatile
    private var detailLoaded = false
    @Volatile
    private var isStopping = false
    private val isStarting = java.util.concurrent.atomic.AtomicBoolean(false)

    val activeSession = sleepRepository.observeActiveSession()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Completed sessions for the Home "This week" rings, the same source History summarizes. */
    val recentSessions: StateFlow<List<SleepSession>> = sleepRepository.observeCompletedSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Session IDs that have at least one recorded epoch row (distinguishes tracked vs manual/diary). */
    val sessionIdsWithEpochs: StateFlow<Set<Long>> = sleepRepository.observeSessionIdsWithEpochs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /**
     * 4.12 Coach v2: data-driven chronotype midpoint (minutes-of-day) for the
     * focus-window sentence. Null until enough alarm-free nights exist.
     */
    val chronotypeMidpointMinutes: StateFlow<Int?> =
        kotlinx.coroutines.flow.combine(
            userProfileRepository.observeProfile(),
            recentSessions
        ) { profile, sessions ->
            profile?.let {
                dev.vic41148.somn.core.domain.usecase.ChronotypeAssessmentUseCase()
                    .assess(it, sessions)
                    .dataDrivenMidpoint
            }?.let { it.hour * 60 + it.minute }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** R1: Settings gate for the Morning Ready verdict + Today outlook cards. */
    val showReadinessCard: StateFlow<Boolean> = preferencesRepository.showReadinessCard
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** Toggleable Home cards (#210), all enabled by default. */
    val showHomeThisWeek: StateFlow<Boolean> = preferencesRepository.showHomeThisWeek
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val showHomeWeeklyRhythm: StateFlow<Boolean> = preferencesRepository.showHomeWeeklyRhythm
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val showHomeSleepDebt: StateFlow<Boolean> = preferencesRepository.showHomeSleepDebt
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val showHomeWindDown: StateFlow<Boolean> = preferencesRepository.showHomeWindDown
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val showHomeSmartAlarm: StateFlow<Boolean> = preferencesRepository.showHomeSmartAlarm
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val showHomeDiary: StateFlow<Boolean> = preferencesRepository.showHomeDiary
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** Compact hypnogram + audio count for the Home Last Night card (#210). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lastSessionEpochs: StateFlow<List<SleepEpoch>> = lastSession
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else sleepRepository.observeEpochs(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val lastSessionAudioCount: StateFlow<Int> = lastSession
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id == null) flowOf(0) else sleepRepository.observeAudioEvents(id).map { it.notableSoundsCount() }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** R2 Rest Mode boundary, null when off, sick nights leave every baseline. */
    val restModeSince: StateFlow<Long?> = preferencesRepository.restModeSince
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** 4.14 (#211): free-running schedule toggle shared by Sleep Chart and Home outlook. */
    val freeRunningSchedule: StateFlow<Boolean> = preferencesRepository.freeRunningSchedule
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Spec §6.6 gamification kill-switch, hides score rings and streaks on Home. */
    val showStreaksScores: StateFlow<Boolean> = preferencesRepository.showStreaksScores
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** User clock-format preference, resolved at the UI layer via resolve24h. */
    val timeFormatPreference: StateFlow<dev.vic41148.somn.core.domain.model.TimeFormatPreference> =
        preferencesRepository.timeFormatPreference
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                dev.vic41148.somn.core.domain.model.TimeFormatPreference.SYSTEM
            )

    /** Spec §5 Smart Alarm card: all alarms, the card picks the next enabled one. */
    val alarms: StateFlow<List<dev.vic41148.somn.core.domain.model.Alarm>> =
        alarmRepository.observeAlarms()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Last-night wearable deltas vs the user's own 14-day median, for the readiness
     * verdict. Null while loading. `VitalsDeviation()` (no data) when Health Connect
     * has nothing, the engine degrades to sleep signals instead of scoring zeros.
     * Suspended Room reads run on Default so the flow never blocks the main thread.
     */
    val readinessVitals: StateFlow<VitalsDeviation?> = kotlinx.coroutines.flow.combine(
        recentSessions,
        restModeSince
    ) { sessions, excludeSince ->
        withContext(Dispatchers.Default) {
            val cutoff = System.currentTimeMillis() - 14 * 24 * 60 * 60 * 1000L
            val window = sessions.filter {
                it.isCompleted && it.countsAsPrimaryNight() && it.startTimeMillis >= cutoff &&
                    (excludeSince == null || it.startTimeMillis < excludeSince)
            }.sortedBy { it.startTimeMillis }
            if (window.isEmpty()) return@withContext null
            val snaps = window.mapNotNull { session ->
                runCatching { sleepRepository.getExternalVitals(session.id) }.getOrNull()
            }.filter { it.hasAnyData }
            vitalsDeviation(snaps)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * R6: prior-day step + active-minute data for the readiness "Yesterday's activity"
     * contributor. Null while loading. Empty `ActivityDeviation()` (or null) when Health
     * Connect has no data, the engine degrades to sleep signals instead of scoring zeros.
     * Re-read on every session change so the Home card refreshes after each tracked night.
     */
    val readinessActivity: StateFlow<ActivityDeviation?> = recentSessions.mapLatest {
        runCatching { healthConnectRepository.readPriorDayActivity() }.getOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * R5 cycle coaching for the Outlook sentence. Null unless cycle tracking is on
     * and the refined phase sits in its luteal window. It uses calendar math with
     * temperature refinement when Health Connect skin temps exist, never as a replacement.
     */
    val cycleCoaching: StateFlow<String?> = recentSessions.mapLatest { sessions ->
        withContext(Dispatchers.Default) {
            val profile = runCatching { userProfileRepository.getProfile() }.getOrNull()
                ?: return@withContext null
            if (!profile.showCycleFeatures) return@withContext null
            val calendarPhase = dev.vic41148.somn.core.domain.model.MenstrualCyclePhase.currentPhase(
                lastPeriodStart = profile.lastPeriodStartDate,
                cycleLength = profile.cycleLength
            )
            val temps = sessions.filter { it.isCompleted }
                .sortedBy { it.startTimeMillis }
                .takeLast(14)
                .mapNotNull { session ->
                    runCatching { sleepRepository.getExternalVitals(session.id) }.getOrNull()
                        ?.avgSkinTemperatureCelsius
                }
            val refined = refinePhase(calendarPhase, temps)
            lutealCoaching(refined.phase)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** R5: the debt plan widens 20 min inside the luteal window. The value is 0 elsewhere. */
    val lutealExtraMinutes: StateFlow<Int> = cycleCoaching.mapLatest { coaching ->
        if (coaching != null) LUTEAL_EXTRA_MINUTES else 0
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    init {
        checkIncompleteSession()
        observeLastSession()
    }

    /**
     * REL-02: detects a tracking session abandoned by a dead/killed [SleepTrackingService]
     * (no [stopTracking] ever called) and finalizes it as partial data rather than leaving
     * it stuck open forever. It runs only when this process does not itself believe tracking is
     * active, a live service in this process always keeps [SleepTrackingService.trackingState]
     * at [TrackingState.TRACKING], so this cannot race a genuinely in-progress night.
     */
    private fun checkIncompleteSession() {
        viewModelScope.launch {
            if (SleepTrackingService.trackingState.value != TrackingState.IDLE) return@launch

            val session = sleepRepository.getActiveSession() ?: return@launch
            val latestEpoch = sleepRepository.getLatestEpoch(session.id)
            val referenceMillis = latestEpoch?.timestampMillis ?: session.startTimeMillis
            val staleThresholdMillis = 2 * EPOCH_DURATION_MS
            val isStale = System.currentTimeMillis() - referenceMillis > staleThresholdMillis

            // An alarm ended this session but the process died before it was scored
            // (AlarmEndedSessionStore marker, based on DevonHope/somn): score it as a
            // normal night ending at the alarm, not as an interrupted partial.
            val endedByAlarm = AlarmEndedSessionStore.get(appContext, session.id)
            when (incompleteFinalizeMode(endedByAlarm?.sessionId, session.id, isStale)) {
                IncompleteFinalizeMode.FULL_ALARM_ENDED -> {
                    finalizeAlarmEndedSession(session, endedByAlarm!!)
                    AlarmEndedSessionStore.clear(appContext, session.id)
                }
                IncompleteFinalizeMode.PARTIAL_STALE ->
                    finalizeIncompleteSession(session)
                IncompleteFinalizeMode.NONE -> Unit
            }
        }
    }

    /** Full finalize for an alarm-ended session the marker survived for. */
    private suspend fun finalizeAlarmEndedSession(
        session: SleepSession,
        ended: AlarmEndedSession
    ) {
        flushPendingFinalEpoch()

        val rawEpochs = sleepRepository.getEpochs(session.id)
        val audioEventsForSession = sleepRepository.getAudioEvents(session.id)
        _audioEvents.value = audioEventsForSession
        val endTimeMillis = maxOf(
            ended.endedAtMillis,
            rawEpochs.maxOfOrNull { it.timestampMillis } ?: session.startTimeMillis
        )
        completeAndScore(
            session = session,
            epochs = rawEpochs,
            audioEvents = audioEventsForSession,
            endTimeMillis = endTimeMillis,
            avgBrpm = ended.avgBrpm
                ?: session.avgBreathingRateBrpm
                ?: SleepTrackingService.currentAvgBrpm.value,
            isPartial = false
        )
    }

    private suspend fun finalizeIncompleteSession(session: SleepSession) {
        // REL-02: the held-back final epoch dies with a hard-killed process (it lives in the
        // service memory). An interrupted stop, the normal stop path that dies mid-flight in
        // THIS process, leaves it pending in the companion flow. Recover it exactly like
        // [stopTracking] does, before reading the epoch list back, so the recovered session
        // includes every epoch this process still could write.
        flushPendingFinalEpoch()

        val rawEpochs = sleepRepository.getEpochs(session.id)
        val audioEventsForSession = sleepRepository.getAudioEvents(session.id)
        val placement = runCatching { preferencesRepository.phonePlacement.first() }
            .getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
        val mode = if (SleepTrackingService.sessionUsedSonar.value) {
            TrackingMode.SONAR
        } else {
            TrackingMode.ACCELEROMETER
        }
        val epochs = finalizeEpochsAdaptively(
            sessionId = session.id,
            epochs = rawEpochs,
            sleepRepository = sleepRepository,
            mode = mode,
            placement = placement,
            audioEvents = audioEventsForSession,
            breathingCorroboration = SleepTrackingService.consumeEpochCorroboration(session.id),
            diagnosticContext = appContext
        )
        val endTimeMillis = epochs.maxOfOrNull { it.timestampMillis } ?: session.startTimeMillis
        val (targetSleepMinutes, oversleepThresholdMinutes) = loadOversleepInputs()

        val partialSession = buildCompletedSession(
            session = session,
            epochs = epochs,
            coughCount = audioEventsForSession.count {
                it.type == dev.vic41148.somn.core.domain.model.AudioEventType.COUGH && !it.excludedFromStats
            },
            endTimeMillis = endTimeMillis,
            avgBrpm = session.avgBreathingRateBrpm,
            isPartial = true,
            targetSleepMinutes = targetSleepMinutes,
            oversleepThresholdMinutes = oversleepThresholdMinutes
        )

        // Same accidental-tap guard as the user-stop path: a stale active row
        // with <2 epochs measured nothing and must not complete as a night.
        if (isDiscardableShortSession(epochs, partialSession)) {
            sleepRepository.deleteSession(partialSession)
            return
        }

        val profile = userProfileRepository.getProfile()
        val cyclePhase = userProfileRepository.getCurrentCyclePhase()
        val score = if (shouldComputeOvernightScore(partialSession, epochs, mode, placement)) {
            calculateScore.scoreDetailsForSession(
                session = partialSession,
                profile = profile,
                efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(partialSession, epochs, mode, placement),
                cyclePhase = cyclePhase,
                averageBedtimeVarianceMinutes = computeBedtimeVarianceMinutes(partialSession)
            ).totalScore
        } else {
            0
        }
        sleepRepository.completeSession(partialSession.copy(sleepScore = score))
        // PR 2: stale-recovered nights take the same single sync path as every other
        // completion (this path previously never reached Health Connect at all).
        syncToHealthConnect(partialSession)
    }

    private fun observeLastSession() {
        viewModelScope.launch {
            // SESS-04: "last night" should show the last main-sleep session, not a same-day nap.
            // Observe continuously so deleting or editing a night immediately refreshes Home (#230).
            sleepRepository.observeMainSleepSessions()
                .map { it.firstOrNull() }
                .distinctUntilChanged()
                .collectLatest { session ->
                    _lastSession.value = session
                    // Do not overwrite detail state once MorningReviewScreen explicitly loaded a session.
                    if (!detailLoaded) {
                        if (session != null) {
                            val sessionEpochs = sleepRepository.getEpochs(session.id)
                            _lastScore.value = scoreDetailsForDisplay(session, sessionEpochs)
                        } else {
                            _lastScore.value = null
                        }
                        _audioEvents.value = session?.let {
                            sleepRepository.getAudioEvents(it.id)
                        } ?: emptyList()
                    }
                }
        }
    }

    fun startTracking(
        context: android.content.Context,
        mode: TrackingMode? = null,
        sessionType: dev.vic41148.somn.core.domain.model.SessionType =
            dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP
    ) {
        if (SleepTrackingService.trackingState.value != TrackingState.IDLE) return
        if (!isStarting.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val resolvedMode = mode ?: preferencesRepository.trackingMode.first()
                // Mutual exclusion: an open diary block (or one waiting on the morning
                // form) must be saved or discarded before sensors start on the same
                // night. Read persisted values fresh - the StateFlow mirrors start at
                // null on cold start and cannot be trusted here.
                if (preferencesRepository.diaryStartMillis.first() != null) return@launch
                if (preferencesRepository.diaryPendingStopMillis.first() != null) return@launch
                val effectiveSessionType = coerceTrackableSessionType(sessionType)
                // Re-check in-flight state and reuse any fresh (< 2 epochs old) unfinalized row
                // rather than creating duplicate active sessions on double-tap or <60s restarts.
                val existing = sleepRepository.getActiveSession()
                val existingId = existing?.let { active ->
                    val latestEpoch = sleepRepository.getLatestEpoch(active.id)
                    val refMillis = latestEpoch?.timestampMillis ?: active.startTimeMillis
                    val isRecent = System.currentTimeMillis() - refMillis <= 2 * EPOCH_DURATION_MS
                    if (isRecent && active.sessionType == effectiveSessionType) active.id else null
                }
                val sessionId = existingId ?: sleepRepository.createSession(
                    System.currentTimeMillis(),
                    sessionType = effectiveSessionType
                )
                SleepTrackingService.startTracking(context, sessionId, resolvedMode)
            } finally {
                isStarting.set(false)
            }
        }
    }

    /**
     * Collects the session's epochs into [epochs] for the live tracking screen.
     *
     * The tracking destination has its own [SleepTrackingViewModel] instance because
     * `hiltViewModel()` is scoped to the destination's `NavBackStackEntry`. Collection
     * therefore has to start on the instance that renders the live screen, not on Home's
     * instance in [startTracking] (which used to leave the tracking screen stuck at
     * "0 epochs recorded"). Idempotent so recompositions and config changes do not stack
     * collectors for the same session.
     */
    fun observeEpochs(sessionId: Long) {
        if (observedEpochSessionId == sessionId && epochObservationJob?.isActive == true) return
        epochObservationJob?.cancel()
        observedEpochSessionId = sessionId
        epochObservationJob = viewModelScope.launch {
            sleepRepository.observeEpochs(sessionId).collect { epochList ->
                _epochs.value = epochList
            }
        }
    }

    fun stopTracking(
        context: android.content.Context,
        onStopped: ((Long?) -> Unit)? = null,
        onDiscarded: (() -> Unit)? = null
    ) {
        if (isStopping) return
        isStopping = true
        viewModelScope.launch {
            var completedSessionId: Long? = null
            var wasDiscarded = false
            try {
                // Keep finalization atomic across TrackingScreen pop / ViewModelStore clearance
                // so SQLCipher completion, Health Connect sync, and NAS backup never abort mid-flight.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val runningSessionId = SleepTrackingService.currentSessionId.value
                    SleepTrackingService.stopTracking(context)

                    val session = (runningSessionId?.let { sleepRepository.getSession(it) }
                        ?: sleepRepository.getActiveSession())
                        ?.takeIf { !it.isCompleted }
                        ?: return@withContext

                    flushPendingFinalEpoch()

                    val epochs = sleepRepository.getEpochs(session.id)
                    val now = System.currentTimeMillis()

                    val sessionAudioEvents = sleepRepository.getAudioEvents(session.id)
                    _audioEvents.value = sessionAudioEvents

                    val persisted = completeAndScore(
                        session = session,
                        epochs = epochs,
                        audioEvents = sessionAudioEvents,
                        endTimeMillis = now,
                        avgBrpm = SleepTrackingService.currentAvgBrpm.value,
                        isPartial = false
                    )
                    // Accidental start/stop taps finalize to nothing: the row is
                    // deleted inside completeAndScore, so there is no Morning
                    // Review to navigate to.
                    if (persisted) completedSessionId = session.id else wasDiscarded = true
                    AlarmEndedSessionStore.clear(appContext, session.id)
                }
            } finally {
                isStopping = false
            }
            if (wasDiscarded) onDiscarded?.invoke() else onStopped?.invoke(completedSessionId)
        }
    }

    /**
     * Shared full finalization for the user-stop and alarm-ended paths: build the completed
     * session, score it, persist it, publish last-session state, fire morning alerts,
     * best-effort Health Connect sync, and enqueue the NAS backup. Epochs/audio must already
     * be flushed to the DB by the caller.
     */
    private suspend fun completeAndScore(
        session: SleepSession,
        epochs: List<SleepEpoch>,
        audioEvents: List<AudioEvent>,
        endTimeMillis: Long,
        avgBrpm: Float?,
        isPartial: Boolean
    ): Boolean {
        val (targetSleepMinutes, oversleepThresholdMinutes) = loadOversleepInputs()
        val placement = runCatching { preferencesRepository.phonePlacement.first() }
            .getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
        val mode = if (SleepTrackingService.sessionUsedSonar.value) {
            TrackingMode.SONAR
        } else {
            TrackingMode.ACCELEROMETER
        }
        val finalizedEpochs = finalizeEpochsAdaptively(
            sessionId = session.id,
            epochs = epochs,
            sleepRepository = sleepRepository,
            mode = mode,
            placement = placement,
            audioEvents = audioEvents,
            breathingCorroboration = SleepTrackingService.consumeEpochCorroboration(session.id),
            diagnosticContext = appContext
        )

        val completedSession = buildCompletedSession(
            session = session,
            epochs = finalizedEpochs,
            coughCount = audioEvents.count {
                it.type == dev.vic41148.somn.core.domain.model.AudioEventType.COUGH && !it.excludedFromStats
            },
            endTimeMillis = endTimeMillis,
            avgBrpm = avgBrpm,
            isPartial = isPartial,
            targetSleepMinutes = targetSleepMinutes,
            oversleepThresholdMinutes = oversleepThresholdMinutes
        )

        // Accidental start/stop taps measure nothing: delete the abandoned row
        // instead of completing a 0-minute session that would poison baselines.
        if (isDiscardableShortSession(finalizedEpochs, completedSession)) {
            sleepRepository.deleteSession(completedSession)
            return false
        }

        val profile = userProfileRepository.getProfile()
        val cyclePhase = userProfileRepository.getCurrentCyclePhase()
        val score = if (shouldComputeOvernightScore(completedSession, finalizedEpochs, mode, placement)) {
            calculateScore.scoreDetailsForSession(
                session = completedSession,
                profile = profile,
                efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(completedSession, finalizedEpochs, mode, placement),
                cyclePhase = cyclePhase,
                averageBedtimeVarianceMinutes = computeBedtimeVarianceMinutes(completedSession)
            )
        } else {
            null
        }
        val scoredSession = completedSession.copy(sleepScore = score?.totalScore ?: 0)

        sleepRepository.completeSession(scoredSession)
        _lastSession.value = scoredSession
        _lastScore.value = score

        notifyMorningAlerts(scoredSession)
        syncToHealthConnect(scoredSession)

        // Trigger NAS sync (silent backup + NAS upload + prune)
        try {
            dev.vic41148.somn.core.data.backup.NasSyncWorker.enqueue(
                context = appContext,
                policy = androidx.work.ExistingWorkPolicy.KEEP
            )
        } catch (e: Exception) {
            android.util.Log.e("SleepTrackingViewModel", "Failed to enqueue NAS sync", e)
        }
        return true
    }

    /**
     * REL-02: writes the service's held-back final epoch if one is still pending, then clears it.
     * Shared by the user-stop path and the incomplete-session recovery path so both recover the
     * same data the 3-epoch smoothing filter deliberately held back. An epoch cannot persist
     * until its successor arrives. Runs on the ViewModel's coroutine, never the main thread,
     * the whole point of the companion flow is that the service must not runBlocking a Room write.
     */
    private suspend fun flushPendingFinalEpoch() {
        val finalEpoch = SleepTrackingService.finalEpoch.value
        if (finalEpoch != null) {
            sleepRepository.insertEpoch(finalEpoch)
            SleepTrackingService.clearFinalEpoch()
        }
    }

    /** Fires the health-context notifications that depend on this morning's completed session. */
    private suspend fun notifyMorningAlerts(session: SleepSession) {
        if (session.hasEstimatedStages()) {
            deepSleepAlertNotifier.checkAndNotify(session.deepSleepPercent.toDouble())
        }

        val profile = userProfileRepository.getProfile() ?: return

        userProfileRepository.getCurrentCyclePhase()?.let { phase ->
            hormonalPhaseNotifier.checkAndNotify(profile, phase)
        }

        if (profile.lifeStage == LifeStage.POSTPARTUM) {
            val lookback = System.currentTimeMillis() - (6L * 7 * 24 * 60 * 60 * 1000)
            // SESS-04: fragmentation risk is a nighttime signal, naps should not count toward it.
            val recentSessions = sleepRepository.getMainSleepSessionsSince(lookback)
            val weeksFragmented = fragmentationUseCase(recentSessions, System.currentTimeMillis())
            ppdRiskNotifier.checkAndNotify(profile, weeksFragmented)
        }
    }

    /**
     * HEALTH-01/02 through the single sync path ([HealthConnectSync], PR 2): the database
     * is the queue, so this syncs the just-completed session and the next foreground pass
     * retries anything it could not reach. Best-effort and opt-in (sync checks the toggle);
     * it never breaks session completion — sync isolates its own failures per session, this
     * catch only guards against the unexpected.
     */
    private suspend fun syncToHealthConnect(session: SleepSession) {
        try {
            healthConnectSync.syncSession(session.id)
        } catch (e: Exception) {
            android.util.Log.e("SleepTrackingViewModel", "Failed to sync to Health Connect", e)
        }
    }

    /**
     * Morning Review must render the session it was opened for, never the shared [lastSession]
     * flow. The tracking stop path fills [lastSession] asynchronously and can race this screen's
     * creation (a relaunch mid-flow previously showed a stale session from a previous night).
     */
    fun observeSession(sessionId: Long): Flow<SleepSession?> = sleepRepository.observeSession(sessionId)

    /** True while the row still exists; discarded short sessions are deleted at stop. */
    suspend fun hasSession(sessionId: Long): Boolean = sleepRepository.getSession(sessionId) != null

    /**
     * Loads the detail state for the given session: score explanation, epochs, audio events.
     * It runs once the session row arrives so it cannot race the stop path commit.
     */
    fun loadSessionDetail(sessionId: Long) {
        detailLoaded = true
        viewModelScope.launch {
            val session = sleepRepository.getSession(sessionId) ?: return@launch
            val sessionEpochs = sleepRepository.getEpochs(sessionId)
            _epochs.value = sessionEpochs
            _lastScore.value = scoreDetailsForDisplay(session, sessionEpochs)
            _audioEvents.value = sleepRepository.getAudioEvents(sessionId)
        }
    }

    // Column-only updates (PR 2): a full-row write from a stale copy could clobber a
    // Health Connect record ID saved mid-edit, and vice versa. Wrap in NonCancellable so
    // popping MorningReviewScreen immediately after Done cannot drop mood or notes.
    fun updateMood(sessionId: Long, mood: Int) {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                // Diary scores are derived from the subjective rating, so a mood
                // edit on a diary night recomputes the stored score with it.
                val session = sleepRepository.getSession(sessionId)
                if (session != null && session.sessionType == SessionType.DIARY) {
                    val targetMinutes =
                        ((userProfileRepository.getProfile()?.targetSleepHours ?: 8.0f) * 60).toInt()
                    val score = diarySessionUseCase.scoreForDuration(
                        sleepMinutes = session.sleepDurationMinutes,
                        subjectiveQuality = mood.coerceIn(1, 5),
                        targetMinutes = targetMinutes
                    )
                    sleepRepository.updateMoodAndScore(sessionId, mood, score)
                } else {
                    sleepRepository.updateMood(sessionId, mood)
                }
            }
        }
    }

    fun updateNotes(sessionId: Long, notes: String, onSaved: (() -> Unit)? = null) {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                sleepRepository.updateNotes(sessionId, notes)
            }
            onSaved?.invoke()
        }
    }

    // ── Diary mode (4.8) ─────────────────────────────────────────────
    // Timestamps only, in DataStore: no service, no sensors, no mic. The open
    // block survives process death; the morning form turns it into a session.

    /**
     * Open diary block start from DataStore, null when idle. Eagerly shared:
     * saveDiaryEntry reads the value itself, so it must stay current even when
     * no screen is collecting (WhileSubscribed would freeze it stale).
     */
    val diaryStartMillis: StateFlow<Long?> = preferencesRepository.diaryStartMillis
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Diary stop tapped in the morning form. Backed by DataStore like the start:
     * process death between Stop and Save must restore the form with the original
     * stop time, not fall back to an open entry awaiting a fresh Stop tap.
     */
    val diaryPendingStopMillis: StateFlow<Long?> = preferencesRepository.diaryPendingStopMillis
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val diarySessionUseCase = DiarySessionUseCase()

    private val isStartingDiary = java.util.concurrent.atomic.AtomicBoolean(false)
    private val isSavingDiaryGuard = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _isSavingDiary = MutableStateFlow(false)

    /** True while a morning-form save is in flight; the Save button disables on it. */
    val isSavingDiary: StateFlow<Boolean> = _isSavingDiary.asStateFlow()

    fun startDiaryEntry(nowMillis: Long = System.currentTimeMillis()) {
        // One log at a time: a diary block during sensor tracking would double-count the night.
        if (SleepTrackingService.trackingState.value != TrackingState.IDLE) return
        if (diaryStartMillis.value != null || diaryPendingStopMillis.value != null) return
        if (!isStartingDiary.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                // Cold-start race: the StateFlow mirrors above can still hold their null
                // initial values while DataStore has a persisted block from a previous
                // process. Read the persisted values fresh and never overwrite them.
                if (SleepTrackingService.trackingState.value != TrackingState.IDLE) return@launch
                if (preferencesRepository.diaryStartMillis.first() != null) return@launch
                if (preferencesRepository.diaryPendingStopMillis.first() != null) return@launch
                preferencesRepository.setDiaryStartMillis(nowMillis)
            } finally {
                isStartingDiary.set(false)
            }
        }
    }

    fun stopDiaryEntry(nowMillis: Long = System.currentTimeMillis()) {
        viewModelScope.launch {
            // Persisted reads only: a cold-start mirror still showing null must not
            // drop a Stop tap, and an already-pending stop keeps its original time.
            if (preferencesRepository.diaryStartMillis.first() == null) return@launch
            if (preferencesRepository.diaryPendingStopMillis.first() != null) return@launch
            preferencesRepository.setDiaryPendingStopMillis(nowMillis)
        }
    }

    fun cancelDiaryEntry() {
        viewModelScope.launch { preferencesRepository.clearDiaryBlock() }
    }

    /**
     * Morning-form save. [onResult] reports null on success or the typed reason
     * the form was rejected; invalid forms keep the entry open with its
     * timestamps intact. [startMillisOverride] / [stopMillisOverride] carry the
     * times the user adjusted in the form; null falls back to the tapped values.
     */
    fun saveDiaryEntry(
        latencyMinutes: Int,
        awakenings: Int,
        wasoMinutes: Int,
        subjectiveQuality: Int,
        notes: String = "",
        startMillisOverride: Long? = null,
        stopMillisOverride: Long? = null,
        onResult: (DiaryValidationError?) -> Unit
    ) {
        // Double-tap lock: a second Save while the first is in flight must never
        // insert a duplicate row for the same block.
        if (!isSavingDiaryGuard.compareAndSet(false, true)) {
            onResult(DiaryValidationError.ALREADY_SAVING)
            return
        }
        _isSavingDiary.value = true
        viewModelScope.launch {
            try {
                // Persisted reads: the mirrors can still be null on cold start, and a
                // block cleared by the first of two racing saves must not save twice.
                val persistedStart = preferencesRepository.diaryStartMillis.first()
                val persistedStop = preferencesRepository.diaryPendingStopMillis.first()
                val start = startMillisOverride ?: persistedStart
                val stop = stopMillisOverride ?: persistedStop
                if (start == null || stop == null) {
                    onResult(DiaryValidationError.ALREADY_SAVING)
                    return@launch
                }
                val targetMinutes = ((userProfileRepository.getProfile()?.targetSleepHours ?: 8.0f) * 60).toInt()
                val oversleepThresholdMinutes = preferencesRepository.oversleepThresholdMinutes.first()
                when (val result = diarySessionUseCase.buildValidated(
                    startMillis = start,
                    stopMillis = stop,
                    latencyMinutes = latencyMinutes,
                    awakenings = awakenings,
                    wasoMinutes = wasoMinutes,
                    subjectiveQuality = subjectiveQuality,
                    targetMinutes = targetMinutes,
                    timezoneId = java.time.ZoneId.systemDefault().id,
                    oversleepThresholdMinutes = oversleepThresholdMinutes,
                    notes = notes
                )) {
                    is DiaryBuildResult.Failure -> onResult(result.error)
                    is DiaryBuildResult.Success -> {
                        // NonCancellable so popping Home mid-save cannot drop the
                        // insert or leave the block half-cleared for a duplicate save.
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            sleepRepository.insertManualSession(result.session)
                            preferencesRepository.clearDiaryBlock()
                        }
                        onResult(null)
                    }
                }
            } finally {
                isSavingDiaryGuard.set(false)
                _isSavingDiary.value = false
            }
        }
    }

    private suspend fun scoreDetailsForDisplay(
        session: SleepSession,
        sessionEpochs: List<SleepEpoch>
    ): SleepScore? {
        if (!session.sessionType.isOvernightScored() || session.sleepScore <= 0) return null
        val profile = userProfileRepository.getProfile()
        if (session.sessionType == SessionType.DIARY) {
            return calculateScore.diaryScoreDetails(
                session = session,
                targetHours = profile?.targetSleepHours ?: 8.0f
            )
        }
        val cyclePhase = userProfileRepository.getCurrentCyclePhase()
        val placement = runCatching { preferencesRepository.phonePlacement.first() }
            .getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
        val mode = runCatching { preferencesRepository.trackingMode.first() }
            .getOrDefault(TrackingMode.ACCELEROMETER)
        if (!shouldComputeOvernightScore(session, sessionEpochs, mode, placement)) return null
        return calculateScore.scoreDetailsForSession(
            session = session,
            profile = profile,
            efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(
                session = session,
                epochs = sessionEpochs,
                mode = mode,
                placement = placement
            ),
            cyclePhase = cyclePhase,
            averageBedtimeVarianceMinutes = computeBedtimeVarianceMinutes(session)
        )
    }

    private suspend fun computeBedtimeVarianceMinutes(session: SleepSession): Float? {
        val recent = runCatching { sleepRepository.getRecentMainSleepSessions(14) }
            .getOrDefault(emptyList())
        return dev.vic41148.somn.core.domain.usecase.bedtimeVarianceMinutes(
            sessions = recent,
            currentSession = session
        )
    }

    /** The target sleep minutes (from the profile, falling back to the 8h domain default) + the configured oversleep threshold. */
    private suspend fun loadOversleepInputs(): Pair<Int, Int> {
        val targetSleepMinutes = ((userProfileRepository.getProfile()?.targetSleepHours ?: 8.0f) * 60).toInt()
        val oversleepThresholdMinutes = preferencesRepository.oversleepThresholdMinutes.first()
        return targetSleepMinutes to oversleepThresholdMinutes
    }

}

/** How an abandoned active session should be finalized on recovery. */
internal enum class IncompleteFinalizeMode { FULL_ALARM_ENDED, PARTIAL_STALE, NONE }

/**
 * Recovery decision for [SleepTrackingViewModel]'s incomplete-session check: a surviving
 * alarm-ended marker for this exact session wins over staleness (the alarm definitively
 * ended the night), a stale session with no marker recovers as partial, anything else is
 * left alone. Pure seam so the decision is unit-testable without the ViewModel graph.
 */
internal fun incompleteFinalizeMode(
    markerSessionId: Long?,
    activeSessionId: Long,
    isStale: Boolean
): IncompleteFinalizeMode = when {
    markerSessionId != null && markerSessionId == activeSessionId ->
        IncompleteFinalizeMode.FULL_ALARM_ENDED
    isStale -> IncompleteFinalizeMode.PARTIAL_STALE
    else -> IncompleteFinalizeMode.NONE
}

/** Defense-in-depth guard: sensor tracking must never persist [SessionType.DIARY] or [SessionType.COMMUTE]. */
internal fun coerceTrackableSessionType(sessionType: SessionType): SessionType = when (sessionType) {
    SessionType.DIARY -> SessionType.MAIN_SLEEP
    SessionType.COMMUTE -> SessionType.NAP
    else -> sessionType
}
