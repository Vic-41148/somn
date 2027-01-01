package dev.vic41148.somn.feature.habits

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.ui.localization.withAppLocale
import dev.vic41148.somn.core.data.repository.HabitLogRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.TimeFormatPreference
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.TagRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.HabitEntry
import dev.vic41148.somn.core.domain.model.HabitLog
import dev.vic41148.somn.core.domain.model.RecoveryPlan
import dev.vic41148.somn.core.domain.model.SleepDebt
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.CaffeineDose
import dev.vic41148.somn.core.domain.usecase.CaffeineOutlook
import dev.vic41148.somn.core.domain.usecase.CaffeinePkUseCase
import dev.vic41148.somn.core.domain.usecase.CaffeineProfile
import dev.vic41148.somn.core.domain.usecase.CorrelationReport
import dev.vic41148.somn.core.domain.usecase.CorrelationUseCase
import dev.vic41148.somn.core.domain.usecase.countsTowardStageBaselines
import dev.vic41148.somn.core.domain.usecase.ShiftFlag
import dev.vic41148.somn.core.domain.usecase.TagImpact
import dev.vic41148.somn.core.domain.usecase.TaggedNight
import dev.vic41148.somn.core.domain.usecase.detectShifts
import dev.vic41148.somn.core.domain.usecase.tagImpact
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

enum class HabitLogFeedback(@param:androidx.annotation.StringRes val messageRes: Int) {
    LOGGED(dev.vic41148.somn.feature.habits.R.string.habit_logged),
    SAVE_FAILED(dev.vic41148.somn.feature.habits.R.string.habit_save_failed)
}

@HiltViewModel
class HabitViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val habitLogRepository: HabitLogRepository,
    private val sleepRepository: SleepRepository,
    private val userProfileRepository: UserProfileRepository,
    private val tagRepository: TagRepository,
    private val sleepDebtUseCase: SleepDebtUseCase,
    private val correlationUseCase: CorrelationUseCase,
    private val preferencesRepository: SomnPreferencesRepository
) : ViewModel() {

    /** User clock-format preference, resolved at the UI layer via resolve24h. */
    val timeFormatPreference: StateFlow<TimeFormatPreference> = preferencesRepository.timeFormatPreference
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TimeFormatPreference.SYSTEM)

    // --- Today's habits ---

    private val currentDate = MutableStateFlow(LocalDate.now())

    fun refreshDate(now: LocalDate = LocalDate.now()) {
        if (currentDate.value != now) {
            currentDate.value = now
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val todayLogs: StateFlow<List<HabitLog>> = currentDate
        .flatMapLatest { date -> habitLogRepository.getLogsForDate(date) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 4.12 F15: today's caffeine curve at the typical bedtime (median onset),
     * null when nothing was logged. Shared by DailyLog and the Home outlook.
     */
    val caffeineOutlook: StateFlow<CaffeineOutlook?> = combine(
        todayLogs,
        preferencesRepository.caffeineSmoker,
        preferencesRepository.hormonalContraception,
        sleepRepository.observeCompletedSessions()
    ) { logs, smoker, hormonal, sessions ->
        val zone = java.time.ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val useCase = CaffeinePkUseCase(
            CaffeineProfile(smoker = smoker, hormonalContraception = hormonal)
        )
        val doses = logs.mapNotNull { log ->
            (log.entry as? HabitEntry.Caffeine)?.let { caffeine ->
                CaffeineDose(
                    milligrams = caffeine.mg.toDouble(),
                    takenAtMillis = today.atTime(caffeine.timeOfDay)
                        .atZone(zone).toInstant().toEpochMilli()
                )
            }
        }
        val referenceMillis = doses.maxOfOrNull { it.takenAtMillis } ?: System.currentTimeMillis()
        val bedtimeMillis = useCase.typicalBedtimeMillis(
            sessions, today, zone, referenceMillis = referenceMillis
        )
        useCase.outlook(doses, bedtimeMillis)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // --- Medication log (ADHD-gated) ---

    val medicationLogs: StateFlow<List<HabitLog>> = habitLogRepository
        .getMedicationLogs(limit = 30)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // --- Sleep debt ---

    private val _sleepDebt = MutableStateFlow<SleepDebt?>(null)
    val sleepDebt: StateFlow<SleepDebt?> = _sleepDebt.asStateFlow()

    private val _recoveryPlan = MutableStateFlow<RecoveryPlan?>(null)
    val recoveryPlan: StateFlow<RecoveryPlan?> = _recoveryPlan.asStateFlow()

    // --- Correlations ---

    private val _correlationReport = MutableStateFlow<CorrelationReport?>(null)
    val correlationReport: StateFlow<CorrelationReport?> = _correlationReport.asStateFlow()

    /** R4: proactive shift flags, empty is the common case, no news is no cards. */
    private val _shiftFlags = MutableStateFlow<List<ShiftFlag>>(emptyList())
    val shiftFlags: StateFlow<List<ShiftFlag>> = _shiftFlags.asStateFlow()

    /** R4: tag presence as binary predictors next to the big-four habits. */
    private val _tagImpacts = MutableStateFlow<List<TagImpact>>(emptyList())
    val tagImpacts: StateFlow<List<TagImpact>> = _tagImpacts.asStateFlow()

    // --- Loading / error ---

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _toastFeedback = MutableStateFlow<HabitLogFeedback?>(null)
    val toastFeedback: StateFlow<HabitLogFeedback?> = _toastFeedback.asStateFlow()

    // --- User profile (for ADHD gating, target sleep hours) ---

    val userProfile = userProfileRepository.observeProfile()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // R4 taxonomy: idempotent, so cold-start seeding is safe for existing users.
            runCatching { tagRepository.ensureDefaultTags() }
        }
        loadDebtAndCorrelations()
    }

    private fun loadDebtAndCorrelations() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val baseFlow = combine(
                    habitLogRepository.getAllLogs(),
                    userProfileRepository.observeProfile(),
                    sleepRepository.observeCompletedSessions(),
                    tagRepository.observeAllTags(),
                    tagRepository.observeSessionTagCount()
                ) { habitLogs, profile, _, _, _ ->
                    Pair(habitLogs, profile)
                }
                combine(
                    baseFlow,
                    currentDate,
                    preferencesRepository.restModeSince
                ) { pair, today, restModeSince ->
                    Triple(pair, today, restModeSince)
                }.collect { (result, today, restModeSince) ->
                    val habitLogs = result.first
                    val profile = result.second
                    val zone = java.time.ZoneId.systemDefault()
                    val cutoff = today.minusDays(15).atStartOfDay(zone).toInstant().toEpochMilli()
                    // Cutoff query prevents split nights or older rows from truncating the 14-day window.
                    val sessions = sleepRepository.getMainSleepSessionsSince(cutoff)
                    val targetMinutes = ((profile?.targetSleepHours ?: 8f) * 60).toInt()

                    val debtAndPlan = sleepDebtUseCase.calculate(
                        sessions = sessions,
                        targetSleepMinutes = targetMinutes,
                        zone = zone,
                        today = today,
                        excludeSinceMillis = restModeSince
                    )
                    _sleepDebt.value = debtAndPlan.first
                    _recoveryPlan.value = debtAndPlan.second

                    // R4: correlations run over a 90-night settled window beside the
                    // 7-night early read, same engine, wider sample, maturity-labeled.
                    val wideSessions = sleepRepository.getRecentMainSleepSessions(100)
                    val epochIds = sleepRepository.getSessionIdsWithEpochs()
                    _correlationReport.value = correlationUseCase.calculate(
                        wideSessions,
                        habitLogs,
                        sessionIdsWithEpochs = epochIds
                    )
                    _shiftFlags.value = kotlinx.coroutines.withContext(
                        kotlinx.coroutines.Dispatchers.Default
                    ) {
                        detectShifts(wideSessions, habitLogs)
                    }
                    _tagImpacts.value = kotlinx.coroutines.withContext(
                        kotlinx.coroutines.Dispatchers.Default
                    ) {
                        computeTagImpacts(wideSessions)
                    }
                    _isLoading.value = false
                }
            } catch (e: Exception) {
                _isLoading.value = false
            }
        }
    }

    /** Groups the last 90 completed nights by tag and runs each through [tagImpact]. */
    private suspend fun computeTagImpacts(sessions: List<SleepSession>): List<TagImpact> {
        val nights = sessions.filter { it.isCompleted && it.countsTowardStageBaselines() }
            .sortedBy { it.startTimeMillis }
            .takeLast(90)
        if (nights.isEmpty()) return emptyList()
        val tagsBySession = nights.associate { session ->
            session.id to runCatching { tagRepository.getTagsForSession(session.id) }
                .getOrDefault(emptyList()).map { it.name }.toSet()
        }
        val locale = appContext.withAppLocale().resources.configuration.locales[0]
        return tagsBySession.values.flatten().distinct().mapNotNull { tagName ->
            tagImpact(
                tagName,
                nights.map { session ->
                    TaggedNight(
                        tagged = tagsBySession[session.id]?.contains(tagName) == true,
                        score = session.sleepScore
                    )
                },
                locale = locale
            )
        }.sortedByDescending { kotlin.math.abs(it.taggedAvgScore - it.untaggedAvgScore) }
    }

    // ---- Actions ----

    fun logEntry(entry: HabitEntry, date: LocalDate = LocalDate.now(), notes: String = "") {
        viewModelScope.launch {
            try {
                habitLogRepository.log(entry, date, notes)
                _toastFeedback.value = HabitLogFeedback.LOGGED
            } catch (e: Exception) {
                _toastFeedback.value = HabitLogFeedback.SAVE_FAILED
            }
        }
    }

    fun deleteLog(log: HabitLog) {
        viewModelScope.launch {
            habitLogRepository.delete(log)
        }
    }

    fun clearToast() {
        _toastFeedback.value = null
    }
}
