package dev.vic41148.somn.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.TimeFormatPreference
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ManualSessionUseCase
import dev.vic41148.somn.core.domain.usecase.bedtimeVarianceMinutes
import dev.vic41148.somn.core.domain.usecase.scoreIncludesEfficiencyAndStages
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Backs the manual-entry form: turns user-entered bed/wake times into a completed
 * (sensor-less) session via [ManualSessionUseCase], scores it with the user's profile
 * targets, and persists it. Exposes a single [saved] event so the screen can pop itself.
 *
 * Validation lives on the screen (the Save button stays disabled until the times are
 * valid), so the screen only ever calls [save] with valid times. The code still checks the
 * use case's null return defensively - it never silently drops an entry the user confirmed.
 */
@HiltViewModel
class ManualSessionViewModel @Inject constructor(
    private val manualSessionUseCase: ManualSessionUseCase,
    private val sleepRepository: SleepRepository,
    private val preferencesRepository: SomnPreferencesRepository,
    private val userProfileRepository: UserProfileRepository,
    private val calculateSleepScoreUseCase: CalculateSleepScoreUseCase
) : ViewModel() {

    /** User clock-format preference, resolved at the UI layer via resolve24h. */
    val timeFormatPreference: StateFlow<TimeFormatPreference> = preferencesRepository.timeFormatPreference
        .stateIn(viewModelScope, SharingStarted.Eagerly, TimeFormatPreference.SYSTEM)

    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved.asStateFlow()

    fun save(
        startTimeMillis: Long,
        endTimeMillis: Long,
        sessionType: SessionType = SessionType.MAIN_SLEEP
    ) {
        viewModelScope.launch {
            val session = manualSessionUseCase.createManualSession(
                startTimeMillis = startTimeMillis,
                endTimeMillis = endTimeMillis,
                sessionType = sessionType
            )
            if (session == null) {
                android.util.Log.w("ManualSessionViewModel", "Rejected manual entry with invalid times")
            } else {
                val profile = runCatching { userProfileRepository.getProfile() }.getOrNull()
                val cyclePhase = runCatching { userProfileRepository.getCurrentCyclePhase() }.getOrNull()
                val score = if (session.sessionType.isOvernightScored()) {
                    val recent = runCatching { sleepRepository.getRecentMainSleepSessions(14) }
                        .getOrDefault(emptyList())
                    calculateSleepScoreUseCase.scoreForSession(
                        session = session,
                        profile = profile,
                        efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(session, emptyList()),
                        cyclePhase = cyclePhase,
                        averageBedtimeVarianceMinutes = bedtimeVarianceMinutes(recent, currentSession = session)
                    )
                } else {
                    0
                }
                sleepRepository.insertManualSession(session.copy(sleepScore = score))
                _saved.value = true
            }
        }
    }
}
