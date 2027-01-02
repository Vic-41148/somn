package dev.vic41148.somn.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.vic41148.somn.core.data.repository.HealthConnectSync
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.TimeFormatPreference
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.EditSessionTimeError
import dev.vic41148.somn.core.domain.usecase.ExportCsvUseCase
import dev.vic41148.somn.core.domain.usecase.ManualSessionUseCase
import dev.vic41148.somn.core.domain.usecase.ReportSummary
import dev.vic41148.somn.core.domain.usecase.WeeklyConsistency
import dev.vic41148.somn.core.domain.usecase.computeConsistency
import dev.vic41148.somn.core.domain.usecase.bedtimeVarianceMinutes
import dev.vic41148.somn.core.domain.usecase.scoreIncludesEfficiencyAndStages
import dev.vic41148.somn.core.domain.usecase.shouldComputeOvernightScore
import dev.vic41148.somn.core.domain.usecase.mainSleepByWakeDay
import dev.vic41148.somn.core.domain.usecase.spentDatesForMonth
import dev.vic41148.somn.core.domain.usecase.spentDatesToCsv
import dev.vic41148.somn.core.domain.usecase.summarizeSessions
import dev.vic41148.somn.core.domain.usecase.toGraceMonthKey
import dev.vic41148.somn.core.domain.usecase.weeklyConsistency
import dev.vic41148.somn.core.domain.usecase.wakeDay
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AnalyticsViewModel @Inject constructor(
    private val sleepRepository: SleepRepository,
    private val tagRepository: dev.vic41148.somn.core.data.repository.TagRepository,
    private val exportCsv: ExportCsvUseCase,
    private val audioClipStore: dev.vic41148.somn.core.data.audio.AudioClipStore,
    private val preferencesRepository: dev.vic41148.somn.core.data.repository.SomnPreferencesRepository,
    private val manualSessionUseCase: ManualSessionUseCase,
    private val userProfileRepository: UserProfileRepository,
    private val calculateSleepScoreUseCase: CalculateSleepScoreUseCase,
    private val healthConnectSync: HealthConnectSync,
    private val healthConnectRepository: dev.vic41148.somn.core.data.repository.HealthConnectRepository
) : ViewModel() {

    val sessions = sleepRepository.observeCompletedSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun observeSession(sessionId: Long): Flow<SleepSession?> =
        sleepRepository.observeSession(sessionId)

    /** Session IDs that have at least one recorded epoch row (distinguishes tracked vs manual/diary). */
    val sessionIdsWithEpochs: StateFlow<Set<Long>> = sleepRepository.observeSessionIdsWithEpochs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /** R2 Rest Mode boundary, null when off, sick nights leave the summary math. */
    val restModeSince: StateFlow<Long?> = preferencesRepository.restModeSince
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** 3.7: drift-aware consistency (free-running) vs fixed-clock scoring. */
    val freeRunningSchedule: StateFlow<Boolean> = preferencesRepository.freeRunningSchedule
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** 4.14 (#211 Phase 2): optional subjective alertness check-ins. */
    val alertnessCheckIns: StateFlow<List<dev.vic41148.somn.core.domain.usecase.AlertnessCheckIn>> =
        preferencesRepository.alertnessCheckIns
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun logAlertnessCheckIn(rating: Int) {
        viewModelScope.launch {
            preferencesRepository.logAlertnessCheckIn(rating)
        }
    }

    /** Report range in days (null = all history). Defaults to 30 so the header reads as "recent". */
    private val _rangeDays = MutableStateFlow<Int?>(30)
    val rangeDays: StateFlow<Int?> = _rangeDays.asStateFlow()

    fun selectRange(days: Int?) {
        _rangeDays.value = days
    }

    /** Calendar day key for ranged windows; refreshed by the init ticker so ranges roll over at midnight. */
    private val currentDay = MutableStateFlow(java.time.LocalDate.now())

    /** Personal sleep target in minutes (profile goal, 8h fallback), the History Sleep-ring denominator. */
    val targetSleepMinutes: StateFlow<Int> = userProfileRepository.observeProfile()
        .map { targetSleepMinutesForHours(it?.targetSleepHours) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 480)

    /** Sessions inside the selected wake-day range, newest first, drives both the header stats and the list. */
    val rangedSessions: StateFlow<List<SleepSession>> = combine(sessions, rangeDays, currentDay) { list, days, day ->
        filterSessionsByWakeWindow(list, days, day, java.time.ZoneId.systemDefault())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** User clock-format preference, resolved at the UI layer via resolve24h. */
    val timeFormatPreference: StateFlow<TimeFormatPreference> = preferencesRepository.timeFormatPreference
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TimeFormatPreference.SYSTEM)

    val trackingMode: StateFlow<dev.vic41148.somn.core.domain.model.TrackingMode> =
        preferencesRepository.trackingMode
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER
            )

    val phonePlacement: StateFlow<dev.vic41148.somn.core.domain.model.PhonePlacement> =
        preferencesRepository.phonePlacement
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS
            )

    /** Builds the score explanation matching persisted score inputs for Session Detail. */
    suspend fun scoreDetailsForSession(
        session: SleepSession,
        epochs: List<dev.vic41148.somn.core.domain.model.SleepEpoch>
    ): dev.vic41148.somn.core.domain.model.SleepScore? {
        if (!session.sessionType.isOvernightScored() || session.sleepScore <= 0) return null
        val profile = runCatching { userProfileRepository.getProfile() }.getOrNull()
        if (session.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY) {
            return calculateSleepScoreUseCase.diaryScoreDetails(
                session = session,
                targetHours = profile?.targetSleepHours ?: 8.0f
            )
        }
        if (!shouldComputeOvernightScore(session, epochs, trackingMode.value, phonePlacement.value)) {
            return null
        }
        val cyclePhase = runCatching { userProfileRepository.getCurrentCyclePhase() }.getOrNull()
        val recent = runCatching { sleepRepository.getRecentMainSleepSessions(14) }
            .getOrDefault(emptyList())
        return calculateSleepScoreUseCase.scoreDetailsForSession(
            session = session,
            profile = profile,
            efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(
                session = session,
                epochs = epochs,
                mode = trackingMode.value,
                placement = phonePlacement.value
            ),
            cyclePhase = cyclePhase,
            averageBedtimeVarianceMinutes = bedtimeVarianceMinutes(recent, currentSession = session)
        )
    }

    /** Spec §6.6 gamification kill-switch, hides streaks/rings/badges everywhere downstream. */
    val showStreaksScores: StateFlow<Boolean> = preferencesRepository.showStreaksScores
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** Session Detail screenshot opt-out, off by default so detail screens stay secured. */
    val allowSleepDetailScreenshots: StateFlow<Boolean> =
        preferencesRepository.allowSleepDetailScreenshots
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val graceMonth: StateFlow<String?> = preferencesRepository.graceMonth
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val graceDatesCsv: StateFlow<String?> = preferencesRepository.graceDatesCsv
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Aggregate stats for the selected range. A null value means an empty range, and the caller shows the empty state. */
    val summary: StateFlow<ReportSummary?> =
        combine(rangedSessions, restModeSince, graceMonth, graceDatesCsv, sessionIdsWithEpochs) { list, since, month, csv, epochIds ->
            summarizeSessions(
                sessions = list,
                excludeSinceMillis = since,
                today = java.time.LocalDate.now(),
                spentDates = spentDatesForMonth(month, csv, java.time.YearMonth.now()),
                sessionIdsWithEpochs = epochIds
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * Spec §6: global Consistency Streak over full history (the range summary above
     * stays range-relative). The ledger records forgiven *dates*, so the write-back
     * converges after one union instead of oscillating the number.
     */
    private data class ConsistencyLedger(
        val result: dev.vic41148.somn.core.domain.usecase.ConsistencyResult,
        val monthKey: String,
        val spent: Set<java.time.LocalDate>
    )

    private val ledger: StateFlow<ConsistencyLedger?> =
        combine(sessions, restModeSince, graceMonth, graceDatesCsv) { list, since, month, csv ->
            if (list.isEmpty()) {
                null
            } else {
                val zone = java.time.ZoneId.systemDefault()
                val today = java.time.LocalDate.now(zone)
                val logged = mainSleepByWakeDay(list, zone).keys
                val frozen = if (since == null) emptySet()
                else generateSequence(
                    java.time.Instant.ofEpochMilli(since).atZone(zone).toLocalDate()
                ) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.toSet()
                val now = java.time.YearMonth.from(today)
                val spent = spentDatesForMonth(month, csv, now)
                val result = computeConsistency(logged, today, spent, frozen)
                ConsistencyLedger(result, now.toGraceMonthKey(), spent)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val consistency: StateFlow<dev.vic41148.somn.core.domain.usecase.ConsistencyResult?> =
        ledger.map { it?.result }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Spec §6.4: rolling 7-day ring data, oldest → newest ending today. */
    val weekly: StateFlow<WeeklyConsistency> = sessions.map { list ->
        val zone = java.time.ZoneId.systemDefault()
        weeklyConsistency(mainSleepByWakeDay(list, zone).keys, java.time.LocalDate.now(zone))
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000),
        WeeklyConsistency(0, List(7) { false })
    )

    init {
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000L)
                val now = java.time.LocalDate.now()
                if (currentDay.value != now) currentDay.value = now
            }
        }
        viewModelScope.launch {
            ledger.collect { entry ->
                if (entry != null && entry.result.newlySpent.isNotEmpty()) {
                    preferencesRepository.recordGraceDates(
                        entry.monthKey,
                        spentDatesToCsv(entry.spent + entry.result.newlySpent)
                    )
                }
            }
        }
    }

    /**
     * R2 vitals dashboard: latest snapshot plus 14-day history, which the code loads off the main
     * thread. Null while loading. An empty list means no wearable data, and the screen explains it.
     */
    val vitalFlags: StateFlow<List<dev.vic41148.somn.core.domain.usecase.VitalFlag>?> =
        sessions.mapLatest { list ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val cutoff = System.currentTimeMillis() - 14 * 24 * 60 * 60 * 1000L
                val window = list.filter { it.isCompleted && it.startTimeMillis >= cutoff }
                    .sortedBy { it.startTimeMillis }
                if (window.isEmpty()) return@withContext emptyList()
                val snaps = window.mapNotNull { session ->
                    runCatching { sleepRepository.getExternalVitals(session.id) }.getOrNull()
                }.filter { it.hasAnyData }
                if (snaps.isEmpty()) return@withContext emptyList()
                dev.vic41148.somn.core.domain.usecase.flagVitals(snaps.last(), snaps)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _selectedSession = MutableStateFlow<SleepSession?>(null)
    val selectedSession: StateFlow<SleepSession?> = _selectedSession.asStateFlow()

    private val _csvExport = MutableStateFlow<String?>(null)
    val csvExport: StateFlow<String?> = _csvExport.asStateFlow()

    private val _selectedSessionIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedSessionIds: StateFlow<Set<Long>> = _selectedSessionIds.asStateFlow()

    private val _exportProgress = MutableStateFlow<Float?>(null)
    val exportProgress: StateFlow<Float?> = _exportProgress.asStateFlow()

    private val _exportStatus = MutableStateFlow<String?>(null)
    val exportStatus: StateFlow<String?> = _exportStatus.asStateFlow()

    fun toggleSelection(sessionId: Long) {
        val current = _selectedSessionIds.value
        _selectedSessionIds.value = if (current.contains(sessionId)) {
            current - sessionId
        } else {
            current + sessionId
        }
    }

    fun clearBulkSelection() {
        _selectedSessionIds.value = emptySet()
    }

    fun deleteSelectedSessions() {
        val ids = _selectedSessionIds.value
        viewModelScope.launch {
            ids.forEach { id ->
                val session = sessions.value.find { it.id == id }
                if (session != null) {
                    sleepRepository.deleteSession(session)
                }
            }
            clearBulkSelection()
        }
    }

    fun exportSelectedSessions(context: android.content.Context, folderUri: android.net.Uri) {
        val sessionIds = _selectedSessionIds.value
        if (sessionIds.isEmpty()) return

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _exportProgress.value = 0f
            try {
                val total = sessionIds.size
                var count = 0
                
                val rootDoc = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, folderUri)
                var clipsWritten = 0
                var clipsFailed = 0

                sessionIds.forEach { sessionId ->
                    val events = sleepRepository.getAudioEventsSynchronous(sessionId)
                    events.forEach { event ->
                        event.clipPath?.let { path ->
                            val file = java.io.File(path)
                            // Null createFile/openOutputStream are SAF failures, not successes:
                            // count them (and missing sources) instead of swallowing with ?. so
                            // the status below never claims clips that were not written.
                            val written = file.exists() && runCatching {
                                val newFile = rootDoc?.createFile("audio/wav", "somn_audio_${sessionId}_${event.id}.wav")
                                    ?: return@runCatching false
                                val stream = context.contentResolver.openOutputStream(newFile.uri)
                                    ?: return@runCatching false
                                stream.use { out ->
                                    // Explicit user export: sealed clips are decrypted here.
                                    out.write(audioClipStore.readClipBytes(path))
                                }
                                true
                            }.getOrDefault(false)
                            if (written) clipsWritten++ else clipsFailed++
                        }
                    }
                    count++
                    _exportProgress.value = count.toFloat() / total
                }
                _exportStatus.value = if (clipsFailed > 0) {
                    "Exported $count sessions ($clipsWritten clips), but $clipsFailed clip(s) could not be written."
                } else {
                    "Exported $count sessions!"
                }
            } catch (e: Exception) {
                _exportStatus.value = "Export failed: ${e.message}"
            } finally {
                _exportProgress.value = null
            }
        }
    }

    fun selectSession(session: SleepSession) {
        _selectedSession.value = session
    }

    fun clearSelection() {
        _selectedSession.value = null
    }

    fun observeAudioEvents(sessionId: Long) = sleepRepository.observeAudioEvents(sessionId)

    fun observeEpochs(sessionId: Long) = sleepRepository.observeEpochs(sessionId)

    fun validateEditWindow(startMillis: Long, endMillis: Long): EditSessionTimeError? =
        manualSessionUseCase.validateEditWindow(startMillis, endMillis)

    /**
     * Updates a completed session's start/end timestamps (and optionally episode type for non-Diary
     * sessions), trims epochs outside `[newStart, newEnd)`, recomputes duration/efficiency/stage
     * metrics and sleep score, persists `editedAtMillis`, and replaces any prior Health Connect
     * record (#144). Returns null on success or a validation error.
     */
    suspend fun editSessionTimes(
        sessionId: Long,
        newStartMillis: Long,
        newEndMillis: Long,
        newSessionType: dev.vic41148.somn.core.domain.model.SessionType? = null
    ): EditSessionTimeError? {
        val now = System.currentTimeMillis()
        manualSessionUseCase.validateEditWindow(newStartMillis, newEndMillis, now)?.let { return it }

        return withContext(NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
            val session = sleepRepository.getSession(sessionId) ?: return@withContext null
            val effectiveType = if (session.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY) {
                dev.vic41148.somn.core.domain.model.SessionType.DIARY
            } else {
                newSessionType ?: session.sessionType
            }
            val typedSession = if (effectiveType == session.sessionType) {
                session
            } else {
                session.copy(sessionType = effectiveType)
            }
            val epochs = sleepRepository.getEpochs(sessionId)
            val profile = runCatching { userProfileRepository.getProfile() }.getOrNull()
            val cyclePhase = runCatching { userProfileRepository.getCurrentCyclePhase() }.getOrNull()
            val targetSleepMinutes = ((profile?.targetSleepHours ?: 8.0f) * 60).toInt()
            val oversleepThresholdMinutes = runCatching {
                preferencesRepository.oversleepThresholdMinutes.first()
            }.getOrDefault(120)

            val edited = manualSessionUseCase.editSessionTimes(
                session = typedSession,
                epochs = epochs,
                newStartMillis = newStartMillis,
                newEndMillis = newEndMillis,
                editedAtMillis = now,
                targetSleepMinutes = targetSleepMinutes,
                oversleepThresholdMinutes = oversleepThresholdMinutes
            ) ?: return@withContext EditSessionTimeError.END_NOT_AFTER_START

            val updatedScore = when {
                edited.session.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY ->
                    dev.vic41148.somn.core.domain.usecase.DiarySessionUseCase().scoreForDuration(
                        sleepMinutes = edited.session.sleepDurationMinutes,
                        subjectiveQuality = if (edited.session.moodRating in 1..5) edited.session.moodRating else 3,
                        targetMinutes = targetSleepMinutes
                    )
                edited.session.sessionType.isOvernightScored() -> {
                    val recent = runCatching { sleepRepository.getRecentMainSleepSessions(14) }
                        .getOrDefault(emptyList())
                    val placement = runCatching { preferencesRepository.phonePlacement.first() }
                        .getOrDefault(dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS)
                    val mode = runCatching { preferencesRepository.trackingMode.first() }
                        .getOrDefault(dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER)
                    if (!shouldComputeOvernightScore(edited.session, edited.keptEpochs, mode, placement)) {
                        0
                    } else {
                        calculateSleepScoreUseCase.scoreForSession(
                            session = edited.session,
                            profile = profile,
                            efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(
                                edited.session,
                                edited.keptEpochs,
                                mode = mode,
                                placement = placement
                            ),
                            cyclePhase = cyclePhase,
                            averageBedtimeVarianceMinutes = bedtimeVarianceMinutes(recent, currentSession = edited.session)
                        )
                    }
                }
                else -> 0
            }
            val finalSession = edited.session.copy(sleepScore = updatedScore)
            val previousHcId = sleepRepository.updateEditedSession(finalSession)
            if (previousHcId != null) {
                runCatching { healthConnectSync.syncSession(sessionId) }
            }
            null
        }
    }

    /**
     * Mood edit with diary score sync: a diary night's synthetic score derives
     * from its subjective rating, so updating the rating recomputes the stored
     * score in the same column-only write. Other session types keep the plain
     * mood column update (their scores do not depend on mood).
     */
    suspend fun updateMood(sessionId: Long, mood: Int) {
        withContext(NonCancellable) {
            val session = sleepRepository.getSession(sessionId) ?: return@withContext
            if (session.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY) {
                val profile = runCatching { userProfileRepository.getProfile() }.getOrNull()
                val targetMinutes = ((profile?.targetSleepHours ?: 8.0f) * 60).toInt()
                val score = dev.vic41148.somn.core.domain.usecase.DiarySessionUseCase().scoreForDuration(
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

    /**
     * Plaintext temp copy of a clip for MediaPlayer. The caller deletes it when done.
     * Legacy plaintext clips return the original file (no copy, nothing to delete).
     */
    fun playableClip(path: String): java.io.File = audioClipStore.playableCopy(path)

    private val exportEpochsCsv = dev.vic41148.somn.core.domain.usecase.ExportSessionEpochsCsvUseCase()

    /**
     * #204 Step 1: one night of epochs as CSV, written to the SAF file the user picked.
     * Supplied [placement]/[mode] are recorded as leading `#` calibration-context
     * lines (P5); app version and device model come from this device at export time.
     */
    fun exportEpochsCsvTo(
        context: android.content.Context,
        epochs: List<dev.vic41148.somn.core.domain.model.SleepEpoch>,
        zone: java.time.ZoneId,
        uri: android.net.Uri,
        placement: dev.vic41148.somn.core.domain.model.PhonePlacement? = null,
        mode: dev.vic41148.somn.core.domain.model.TrackingMode? = null
    ) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = runCatching {
                val appVersion = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull()
                val csv = exportEpochsCsv(
                    epochs = epochs,
                    zone = zone,
                    placement = placement,
                    mode = mode,
                    appVersion = appVersion,
                    deviceModel = android.os.Build.MODEL
                )
                context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                    out.write(csv.toByteArray(Charsets.UTF_8))
                } ?: error("Could not open the destination")
                true
            }.getOrElse { e ->
                android.util.Log.e("AnalyticsViewModel", "Epoch CSV export failed", e)
                false
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(
                    context,
                    context.getString(if (ok) R.string.csv_saved else R.string.csv_save_failed),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    /** Single-clip share: decrypts the sealed clip straight into the SAF file. */
    fun exportClipTo(
        context: android.content.Context,
        event: dev.vic41148.somn.core.domain.model.AudioEvent,
        uri: android.net.Uri
    ) {
        val path = event.clipPath ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = try {
                // A null stream is a failed save, not a successful no-op.
                val stream = context.contentResolver.openOutputStream(uri)
                if (stream == null) {
                    false
                } else {
                    stream.use { out ->
                        out.write(audioClipStore.readClipBytes(path))
                    }
                    true
                }
            } catch (e: Exception) {
                android.util.Log.e("AnalyticsViewModel", "Clip export failed", e)
                false
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(
                    context,
                    context.getString(if (ok) R.string.clip_saved else R.string.clip_save_failed),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    /** Bulk clip export: decrypts every session clip into one SAF ZIP with a manifest CSV. */
    fun exportAllClipsZipTo(
        context: android.content.Context,
        events: List<dev.vic41148.somn.core.domain.model.AudioEvent>,
        uri: android.net.Uri
    ) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val exported = try {
                val stream = context.contentResolver.openOutputStream(uri, "wt")
                if (stream == null) {
                    0
                } else {
                    stream.use { out ->
                        writeClipsZip(events, audioClipStore::readClipBytes, out)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("AnalyticsViewModel", "Clips ZIP export failed", e)
                0
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(
                    context,
                    if (exported > 0) {
                        context.getString(R.string.clips_zip_saved, exported)
                    } else {
                        context.getString(R.string.clips_zip_save_failed)
                    },
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    /** HEALTH-01: one-shot fetch. An external sync writes external vitals once per sync, so the screen needs no live-updating Flow. */
    suspend fun getExternalVitals(sessionId: Long) = sleepRepository.getExternalVitals(sessionId)

    /** 4.7 (F09/D6): retrospective HR/HRV confidence check; never mutates stored stages. */
    suspend fun assessWearableFusion(
        session: SleepSession,
        epochs: List<dev.vic41148.somn.core.domain.model.SleepEpoch>,
        restingHeartRateBpm: Float?
    ): dev.vic41148.somn.core.domain.usecase.WearableFusionAssessment? {
        if (epochs.isEmpty() || session.endTimeMillis <= session.startTimeMillis) return null
        val samples = runCatching {
            healthConnectRepository.readTimestampedVitalsForSession(
                start = java.time.Instant.ofEpochMilli(session.startTimeMillis),
                end = java.time.Instant.ofEpochMilli(session.endTimeMillis)
            )
        }.getOrDefault(emptyList())
        return dev.vic41148.somn.core.domain.usecase.WearableVitalsFusionUseCase.assess(
            epochs = epochs,
            samples = samples,
            restingHeartRateBpm = restingHeartRateBpm
        )
    }

    fun deleteSession(session: SleepSession) {
        viewModelScope.launch {
            sleepRepository.deleteSession(session)
            _selectedSession.value = null
        }
    }

    /** R3 Reports: distinct tag names across sessions, for the report + PDF tag list. */
    suspend fun tagNamesFor(sessionIds: List<Long>): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            sessionIds.flatMap { id ->
                runCatching { tagRepository.getTagsForSession(id) }.getOrDefault(emptyList())
            }.map { it.name }.distinct()
        }

    /** R4: all tags for the Session Detail picker, seeded with the default taxonomy. */
    val allTags = tagRepository.observeAllTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun ensureDefaultTags() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { tagRepository.ensureDefaultTags() }
        }
    }

    fun observeSessionTags(sessionId: Long) = tagRepository.observeTagsForSession(sessionId)

    fun toggleSessionTag(sessionId: Long, tagId: Long, attached: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { tagRepository.ensureDefaultTags() }
            if (attached) tagRepository.removeTagFromSession(sessionId, tagId)
            else tagRepository.addTagToSession(sessionId, tagId)
        }
    }

    fun exportAllSessions() {
        viewModelScope.launch {
            val allSessions = sessions.value
            val epochIds = sleepRepository.getSessionIdsWithEpochs()
            val csv = exportCsv(allSessions, sessionIdsWithEpochs = epochIds)
            _csvExport.value = csv
        }
    }

    fun clearExport() {
        _exportStatus.value = null
        _csvExport.value = null
    }
}

/** Profile sleep target in minutes, 8h fallback when no profile/target is stored. */
internal fun targetSleepMinutesForHours(targetSleepHours: Float?): Int =
    ((targetSleepHours ?: 8.0f) * 60).toInt()

/**
 * Sessions whose wake day falls inside the last [days] calendar days ending
 * [today] (null [days] = all history), the canonical window shared with Home
 * "This Week" and Reports. A night starting the evening before [today] minus
 * days-1 and waking on that first day is inside; future wake days are not.
 */
internal fun filterSessionsByWakeWindow(
    sessions: List<SleepSession>,
    days: Int?,
    today: java.time.LocalDate,
    zone: java.time.ZoneId
): List<SleepSession> {
    if (days == null) return sessions
    val window = today.minusDays(days - 1L)..today
    return sessions.filter { it.wakeDay(zone) in window }
}

/** RFC 4180 quoting: quote only when the field contains comma, quote, CR, or LF. */
private fun csvEscape(value: String): String =
    if (value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
        "\"" + value.replace("\"", "\"\"") + "\""
    } else {
        value
    }

private fun formatScore(value: Float?): String =
    value?.let { String.format(java.util.Locale.US, "%.4f", it) } ?: ""

/**
 * Decrypts and writes every event with a clip into one chronological ZIP
 * archive plus a `manifest.csv` index. Unreadable or empty clips are skipped
 * so one damaged file cannot abort the export of the rest of the night.
 */
internal fun writeClipsZip(
    events: List<dev.vic41148.somn.core.domain.model.AudioEvent>,
    readBytes: (String) -> ByteArray,
    output: java.io.OutputStream
): Int {
    val withClips = events.filter { it.clipPath != null }.sortedBy { it.timestampMillis }
    if (withClips.isEmpty()) return 0
    val manifestLines = mutableListOf(
        "filename,event_id,type,timestamp_ms,duration_s,intensity_db,excluded_from_stats," +
            "raw_label,confidence,snore_probability"
    )
    var exported = 0
    java.util.zip.ZipOutputStream(output).use { zip ->
        for (event in withClips) {
            val path = event.clipPath ?: continue
            val bytes = try {
                readBytes(path)
            } catch (_: Exception) {
                continue
            }
            if (bytes.isEmpty()) continue
            val name = String.format(
                java.util.Locale.US,
                "%03d_%s_%d_%ds_%ddB.wav",
                exported + 1,
                event.type.name.lowercase(java.util.Locale.US),
                event.timestampMillis,
                event.durationSeconds,
                event.intensityDecibels
            )
            zip.putNextEntry(java.util.zip.ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
            manifestLines += "$name,${event.id},${event.type.name},${event.timestampMillis}," +
                "${event.durationSeconds},${event.intensityDecibels},${event.excludedFromStats}," +
                "${csvEscape(event.rawLabel.orEmpty())},${formatScore(event.confidence)}," +
                formatScore(event.snoreProbability)
            exported++
        }
        if (exported > 0) {
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.csv"))
            zip.write(manifestLines.joinToString("\n").toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
    return exported
}
