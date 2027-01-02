package dev.vic41148.somn.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.vic41148.somn.core.data.repository.HealthConnectRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.domain.model.BiologicalSex
import dev.vic41148.somn.core.domain.model.HealthConnectStatus
import dev.vic41148.somn.core.domain.model.ImportWarning
import dev.vic41148.somn.core.domain.model.HemisphereOverride
import dev.vic41148.somn.core.domain.model.LifeStage
import dev.vic41148.somn.core.domain.model.ThemeMode
import dev.vic41148.somn.core.domain.model.TimeFormatPreference
import dev.vic41148.somn.core.domain.model.TrackingMode
import dev.vic41148.somn.core.domain.model.UserProfile
import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ExportClinicianPacketUseCase
import dev.vic41148.somn.core.domain.usecase.ExportCsvUseCase
import dev.vic41148.somn.core.domain.usecase.ExportJsonUseCase
import dev.vic41148.somn.core.domain.usecase.FilterDuplicateSessionsUseCase
import dev.vic41148.somn.core.domain.usecase.ImportSleepAsAndroidUseCase
import dev.vic41148.somn.core.domain.usecase.scoreIncludesEfficiencyAndStages
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import javax.inject.Inject

import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.backup.BoundedInputStream
import dev.vic41148.somn.core.data.backup.MAX_STREAMING_CSV_IMPORT_BYTES
import dev.vic41148.somn.core.data.backup.NasClient
import dev.vic41148.somn.core.data.backup.NasSyncWorker
import dev.vic41148.somn.core.data.backup.NasTestResult
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.domain.model.NasConfig
import dev.vic41148.somn.core.domain.model.NasProtocol
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

/**
 * F-R4: after an encrypted restore, offer to adopt the key the user just proved they
 * hold when it differs from the stored recovery key, so the next (plaintext, keyless)
 * backup does not silently replace an encrypted history the new install cannot read.
 */
internal fun shouldOfferAdoptedRestoreKey(
    usedPassphrase: Boolean,
    entered: String?,
    stored: String?
): Boolean = usedPassphrase && !entered.isNullOrBlank() && entered != stored

/**
 * F-R7: a restart is forced after a successful swap, and after any failure once Room
 * was closed for the swap — the process cannot keep serving queries from the old file
 * handle. Failures before the swap and the needs-destination pause changed nothing,
 * so the app simply stays open.
 */
internal fun restoreRequiresRestart(result: BackupRepository.RestoreResult): Boolean =
    when (result) {
        is BackupRepository.RestoreResult.SuccessRestartRequired -> true
        is BackupRepository.RestoreResult.Failure -> result.databaseClosed
        BackupRepository.RestoreResult.NeedsSafetyCopyDestination -> false
    }

/**
 * 1.10: restore closes Room and swaps the database file underneath the tracking
 * service, which may still be writing epochs. Refuse while tracking is anything
 * other than IDLE so Room is never closed mid-write; nothing is touched on refusal.
 */
internal fun restoreBlockedByTracking(
    state: dev.vic41148.somn.feature.tracking.service.TrackingState
): Boolean =
    state != dev.vic41148.somn.feature.tracking.service.TrackingState.IDLE

/**
 * F-R2: the restore attempt to retry once the user picks a safety-copy destination.
 * Holds the backup uri (as a string) and passphrase in memory only; [consume] returns
 * the attempt exactly once, [clear] drops it when the user cancels the restore.
 */
internal class PendingRestoreRetry {

    data class Attempt(val uri: String, val passphrase: String?)

    private var attempt: Attempt? = null

    val hasPending: Boolean get() = attempt != null

    fun store(uri: String, passphrase: String?) {
        attempt = Attempt(uri, passphrase)
    }

    fun consume(): Attempt? {
        val stored = attempt
        attempt = null
        return stored
    }

    fun clear() {
        attempt = null
    }
}

/**
 * F-B4: a freshly generated recovery key awaiting the user's confirmation. It is
 * shown once but NOT persisted as the active passphrase until the user confirms
 * saving it ([takeForActivation]); dismissing the dialog ([abandon]) discards it
 * and leaves any existing key active, so a stray tap can no longer strand every
 * future backup behind a key nobody holds.
 */
internal class PendingRecoveryKey {

    private var key: String? = null
    private var active: String? = null

    val hasPending: Boolean get() = key != null

    /** The confirmed key the ViewModel may persist as the active passphrase. */
    val activeKey: String? get() = active

    fun offer(newKey: String) {
        key = newKey
    }

    fun peek(): String? = key

    fun takeForActivation(): String? {
        val pending = key
        key = null
        return pending
    }

    /** Moves the pending key to active and returns it for persisting; null if none pending. */
    fun confirmActivation(): String? {
        val pending = takeForActivation() ?: return null
        active = pending
        return pending
    }

    fun abandon() {
        key = null
    }
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val sleepRepository: SleepRepository,
    private val habitLogRepository: dev.vic41148.somn.core.data.repository.HabitLogRepository,
    private val preferencesRepository: dev.vic41148.somn.core.data.repository.SomnPreferencesRepository,
    private val backupRepository: BackupRepository,
    private val exportCsv: ExportCsvUseCase,
    private val nasClient: NasClient,
    private val healthConnectRepository: HealthConnectRepository,
    private val exportJson: ExportJsonUseCase,
    private val importSleepAsAndroid: ImportSleepAsAndroidUseCase,
    private val filterDuplicateSessions: FilterDuplicateSessionsUseCase,
    private val calculateScore: CalculateSleepScoreUseCase,
    private val portableCrypto: PortableCrypto,
    private val userProfileRepository: dev.vic41148.somn.core.data.repository.UserProfileRepository,
    private val yamnetModelRepository: dev.vic41148.somn.core.data.model.YamnetModelRepository,
    private val windDownScheduler: dev.vic41148.somn.core.notifications.WindDownReminderScheduler,
    private val alarmScheduler: dev.vic41148.somn.core.domain.repository.AlarmScheduler
) : ViewModel() {

    /**
     * The ViewModel holds a freshly generated recovery key only until the user dismisses it. It is never read back
     * out of storage for display, this is the one and only time they can write it down.
     */
    private val _newRecoveryKey = MutableStateFlow<String?>(null)
    val newRecoveryKey: StateFlow<String?> = _newRecoveryKey.asStateFlow()

    /** Generated-but-unconfirmed key (F-B4); persisted only via confirm/save-to-file. */
    private val pendingRecoveryKey = PendingRecoveryKey()

    /** Set once a restore replaced the database and the process needs restarting. */
    private val _restartRequired = MutableStateFlow(false)
    val restartRequired: StateFlow<Boolean> = _restartRequired.asStateFlow()

    /**
     * The passphrase an encrypted restore was opened with, held in memory only until the
     * user accepts or declines adopting it as the recovery key (F-R4). Never persisted
     * before [confirmAdoptRestoreKey].
     */
    private val _adoptRestoreKeyOffer = MutableStateFlow<String?>(null)
    val adoptRestoreKeyOffer: StateFlow<String?> = _adoptRestoreKeyOffer.asStateFlow()

    /**
     * The restore attempt paused because no safety-copy destination was usable (F-R2);
     * [needsSafetyCopyDestination] tells the UI to ask for one and retry. In memory
     * only, like the adopt-key offer — the passphrase is never persisted here.
     */
    private val pendingRestoreRetry = PendingRestoreRetry()
    private val _needsSafetyCopyDestination = MutableStateFlow(false)
    val needsSafetyCopyDestination: StateFlow<Boolean> =
        _needsSafetyCopyDestination.asStateFlow()

    /**
     * P2-19: the last restore failure reason, shown persistently on the backup
     * screen until the next attempt or a success. The transient export-status
     * snackbar alone left users staring at a closed dialog with no reason.
     */
    private val _lastRestoreError = MutableStateFlow<String?>(null)
    val lastRestoreError: StateFlow<String?> = _lastRestoreError.asStateFlow()

    // Declared before the init block on purpose: init launches ~30 collectors that write
    // this, and on a cold entry (main thread busy verifying classes) a fast resume can
    // win the race against the rest of construction, a later declaration NPEs under R8.
    private val _settings = MutableStateFlow(SettingsState())

    init {
        // Target Sleep Hours used to be purely local ViewModel state. The slider updated
        // _settings.value but never touched the stored UserProfile, so it always displayed the
        // hardcoded 8.0f default regardless of the user's actual saved target. The old code
        // silently discarded any change the user made, score calculation, oversleep detection, and
        // sleep debt targets all read profile.targetSleepHours directly and never saw the edit.
        collectInto(userProfileRepository.observeProfile()) { state, profile ->
            state.copy(
                targetSleepHours = profile?.targetSleepHours ?: 8.0f,
                dateOfBirth = profile?.dateOfBirth,
                biologicalSex = profile?.biologicalSex ?: BiologicalSex.NOT_SPECIFIED,
                lifeStage = profile?.lifeStage ?: LifeStage.DEFAULT,
                adhdMode = profile?.neurodivergentProfile?.adhdMode ?: false,
                asdMode = profile?.neurodivergentProfile?.asdMode ?: false,
                cycleLength = profile?.cycleLength ?: 28,
                lastPeriodStartDate = profile?.lastPeriodStartDate,
                pregnancyTrimester = profile?.pregnancyTrimester,
            )
        }
        collectInto(preferencesRepository.backupPassphraseSet) { state, isSet ->
            state.copy(backupPassphraseSet = isSet)
        }
        collectInto(preferencesRepository.healthConnectEnabled) { state, enabled ->
            state.copy(healthConnectEnabled = enabled)
        }
        collectInto(preferencesRepository.yamnetClassificationEnabled) { state, enabled ->
            state.copy(yamnetClassificationEnabled = enabled)
        }
        collectInto(preferencesRepository.hapticsEnabled) { state, enabled ->
            state.copy(hapticsEnabled = enabled)
        }
        collectInto(preferencesRepository.hapticsIntensity) { state, intensity ->
            state.copy(hapticsIntensity = intensity)
        }
        collectInto(sleepRepository.observeUnsyncedToHealthConnectCount()) { state, count ->
            state.copy(healthConnectUnsyncedCount = count)
        }
        collectInto(preferencesRepository.selectedCaptchaTaskId) { state, taskId ->
            state.copy(selectedCaptchaTaskId = taskId)
        }
        collectInto(preferencesRepository.qrCodeValue) { state, value ->
            state.copy(qrCodeValue = value)
        }
        collectInto(preferencesRepository.backupUri) { state, uri ->
            state.copy(backupUri = uri)
        }
        // Legacy plaintext warning (F-R1): the check touches the document tree, so it
        // runs on its own guarded collector instead of inside the synchronous state fold above.
        viewModelScope.launch {
            guardedCollect(
                preferencesRepository.backupUri.map { uri ->
                    uri != null && backupRepository.legacyPlaintextPresent()
                },
                onEmit = { legacy ->
                    _settings.value = _settings.value.copy(legacyPlaintextBackupPresent = legacy)
                },
                onFailure = { e -> android.util.Log.e("SettingsViewModel", "Legacy backup check failed", e) }
            )
        }
        collectInto(preferencesRepository.trackingMode) { state, mode ->
            state.copy(trackingMode = mode)
        }
        collectInto(preferencesRepository.nasEnabled) { state, enabled ->
            state.copy(nasEnabled = enabled)
        }
        collectInto(preferencesRepository.nasHost) { state, host ->
            state.copy(nasHost = host)
        }
        collectInto(preferencesRepository.nasPath) { state, path ->
            state.copy(nasPath = path)
        }
        collectInto(preferencesRepository.nasUsername) { state, user ->
            state.copy(nasUsername = user)
        }
        // REL-05: WebDAV is the only implemented transport. Installs that stored "SMB" or
        // "NFS" before the picker was gated are coerced back to it rather than left
        // pointing at a protocol NasProtocol no longer even defines.
        collectInto(preferencesRepository.nasProtocol) { state, proto ->
            state.copy(nasProtocol = if (proto == "WEBDAV") proto else "WEBDAV")
        }
        collectInto(preferencesRepository.nasUseHttps) { state, useHttps ->
            state.copy(nasUseHttps = useHttps)
        }
        collectInto(preferencesRepository.nasPort) { state, port ->
            state.copy(nasPort = port)
        }
        collectInto(preferencesRepository.oversleepThresholdMinutes) { state, minutes ->
            state.copy(oversleepThresholdMinutes = minutes)
        }
        collectInto(preferencesRepository.wakeVerificationEnabled) { state, enabled ->
            state.copy(wakeVerificationEnabled = enabled)
        }
        collectInto(preferencesRepository.wakeVerificationWindowSeconds) { state, seconds ->
            state.copy(wakeVerificationWindowSeconds = seconds)
        }
        collectInto(preferencesRepository.dockBubbleOnPress) { state, enabled ->
            state.copy(dockBubbleOnPress = enabled)
        }
        collectInto(preferencesRepository.useDynamicColor) { state, enabled ->
            state.copy(useDynamicColor = enabled)
        }
        collectInto(preferencesRepository.themeMode) { state, mode ->
            state.copy(themeMode = mode)
        }
        collectInto(preferencesRepository.timeFormatPreference) { state, pref ->
            state.copy(timeFormatPreference = pref)
        }
        collectInto(preferencesRepository.showReadinessCard) { state, enabled ->
            state.copy(showReadinessCard = enabled)
        }
        collectInto(preferencesRepository.showHomeThisWeek) { state, enabled ->
            state.copy(showHomeThisWeek = enabled)
        }
        collectInto(preferencesRepository.showHomeWeeklyRhythm) { state, enabled ->
            state.copy(showHomeWeeklyRhythm = enabled)
        }
        collectInto(preferencesRepository.showHomeSleepDebt) { state, enabled ->
            state.copy(showHomeSleepDebt = enabled)
        }
        collectInto(preferencesRepository.showHomeWindDown) { state, enabled ->
            state.copy(showHomeWindDown = enabled)
        }
        collectInto(preferencesRepository.showHomeSmartAlarm) { state, enabled ->
            state.copy(showHomeSmartAlarm = enabled)
        }
        collectInto(preferencesRepository.showHomeDiary) { state, enabled ->
            state.copy(showHomeDiary = enabled)
        }
        collectInto(preferencesRepository.restModeSince) { state, since ->
            state.copy(restModeSince = since)
        }
        collectInto(preferencesRepository.showStreaksScores) { state, enabled ->
            state.copy(showStreaksScores = enabled)
        }
        collectInto(preferencesRepository.windDownReminder) { state, enabled ->
            state.copy(windDownReminder = enabled)
        }
        collectInto(preferencesRepository.hemisphereOverride) { state, override ->
            state.copy(hemisphereOverride = override)
        }
        collectInto(preferencesRepository.snoreNudgeEnabled) { state, enabled ->
            state.copy(snoreNudgeEnabled = enabled)
        }
        collectInto(preferencesRepository.clipRetentionDays) { state, days ->
            state.copy(clipRetentionDays = days)
        }
        collectInto(preferencesRepository.bystanderNoticeShown) { state, shown ->
            state.copy(bystanderNoticeShown = shown)
        }
        collectInto(preferencesRepository.appLockEnabled) { state, enabled ->
            state.copy(appLockEnabled = enabled)
        }
        collectInto(preferencesRepository.allowSleepDetailScreenshots) { state, enabled ->
            state.copy(allowSleepDetailScreenshots = enabled)
        }
        // 1.12: last automatic-backup story for the Data Export & Backup screen.
        collectInto(preferencesRepository.lastBackupSuccessMillis) { state, millis ->
            state.copy(lastBackupSuccessMillis = millis)
        }
        collectInto(preferencesRepository.lastBackupError) { state, error ->
            state.copy(lastBackupError = error)
        }
        collectInto(preferencesRepository.consecutiveBackupFailures) { state, failures ->
            state.copy(consecutiveBackupFailures = failures)
        }
        collectInto(preferencesRepository.freeRunningSchedule) { state, enabled ->
            state.copy(freeRunningSchedule = enabled)
        }
        collectInto(preferencesRepository.caffeineSmoker) { state, enabled ->
            state.copy(caffeineSmoker = enabled)
        }
        collectInto(preferencesRepository.hormonalContraception) { state, enabled ->
            state.copy(hormonalContraception = enabled)
        }
        collectInto(preferencesRepository.smartWakeMinMagnitude) { state, mag ->
            state.copy(smartWakeMinMagnitude = mag)
        }
        collectInto(preferencesRepository.smartWakeEnabled) { state, enabled ->
            state.copy(smartWakeEnabled = enabled)
        }
        collectInto(preferencesRepository.phonePlacement) { state, placement ->
            state.copy(phonePlacement = placement)
        }
        collectInto(preferencesRepository.micSensitivityOffsetDb) { state, offset ->
            state.copy(micSensitivityOffsetDb = offset)
        }
        collectInto(preferencesRepository.saveAudioClips) { state, enabled ->
            state.copy(saveAudioClips = enabled)
        }
        collectInto(preferencesRepository.recordTalkAnomalyClips) { state, enabled ->
            state.copy(recordTalkAnomalyClips = enabled)
        }
    }

    /**
     * Subscribes a DataStore/Room-backed flow and folds each emission into [SettingsState].
     * It logs and swallows any stream failure (corrupted DataStore file, unexpected Room error)
     * so it can never crash the app the moment Settings opens. Mirrors the exception-proofing of
     * [refreshHealthConnectStatus]: a dead flow leaves the last known value in place rather than
     * killing the process. Every init-block subscription funnels through this.
     */
    private fun <T> collectInto(
        flow: Flow<T>,
        onEmit: (SettingsState, T) -> SettingsState
    ) {
        viewModelScope.launch {
            guardedCollect(
                flow,
                onEmit = { value -> _settings.value = onEmit(_settings.value, value) },
                onFailure = { e -> android.util.Log.e("SettingsViewModel", "Settings flow failed", e) }
            )
        }
    }

    // Settings state
    data class SettingsState(
        val targetSleepHours: Float = 8.0f,
        /** Personal profile mirrors for the Profile settings section (#115). */
        val dateOfBirth: LocalDate? = null,
        val biologicalSex: BiologicalSex = BiologicalSex.NOT_SPECIFIED,
        val lifeStage: LifeStage = LifeStage.DEFAULT,
        val adhdMode: Boolean = false,
        val asdMode: Boolean = false,
        val cycleLength: Int = 28,
        val lastPeriodStartDate: LocalDate? = null,
        val pregnancyTrimester: Int? = null,
        val sensorMode: String = "Accelerometer",
        val oversleepThresholdMinutes: Int = 60,
        val wakeVerificationEnabled: Boolean = true,
        val wakeVerificationWindowSeconds: Int = 15,
        /** 3.10: minimum movement magnitude (0.00..0.20 m/s^2) to trigger smart early wake. */
        val smartWakeMinMagnitude: Float = 0f,
        /** 3.10: master switch for smart early wake; per-alarm windows still apply when on. */
        val smartWakeEnabled: Boolean = true,
        /** 3.1: phone placement preset scaling adaptive staging thresholds. */
        val phonePlacement: dev.vic41148.somn.core.domain.model.PhonePlacement =
            dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS,
        /** 3.5 (#41): mic sensitivity offset in dB (-6..+6 slider, default 0). */
        val micSensitivityOffsetDb: Float = 0f,
        /** Master opt-in for WAV clip saving of any event type (default false). */
        val saveAudioClips: Boolean = false,
        /** 4.3 (S5): opt-in WAV clip saving for TALK/ANOMALY events (default false). */
        val recordTalkAnomalyClips: Boolean = false,
        /** Dock bubble pops on touch instead of only after a press-and-hold. */
        val dockBubbleOnPress: Boolean = true,
        /** THEME-01: whether Material You tints the app from the wallpaper on Android 12+. */
        val useDynamicColor: Boolean = true,
        /** R1: whether the Morning Ready verdict + Today outlook cards show on Home. */
        val showReadinessCard: Boolean = true,
        /** Home card visibility toggles (#210), all shown by default. */
        val showHomeThisWeek: Boolean = true,
        val showHomeWeeklyRhythm: Boolean = true,
        val showHomeSleepDebt: Boolean = true,
        val showHomeWindDown: Boolean = true,
        val showHomeSmartAlarm: Boolean = true,
        val showHomeDiary: Boolean = true,
        /** R2: Rest Mode start timestamp, null when off. */
        val restModeSince: Long? = null,
        /** Spec §6.6: hides streaks, score rings and badges, raw data stays. */
        val showStreaksScores: Boolean = true,
        /** Spec §6.6: adaptive wind-down nudge, off by default. */
        val windDownReminder: Boolean = false,
        /** Which hemisphere seasonal analysis assumes. AUTO keeps the timezone heuristic. */
        val hemisphereOverride: HemisphereOverride = HemisphereOverride.AUTO,
        val snoreNudgeEnabled: Boolean = true,
        /** Days sleep-talk recordings are kept. 0 means keep forever. */
        val clipRetentionDays: Int =
            dev.vic41148.somn.core.data.repository.SomnPreferencesRepository.DEFAULT_CLIP_RETENTION_DAYS,
        /** Pinned color scheme. SYSTEM follows the OS, LIGHT/DARK pin it. */
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        /** Clock format. SYSTEM is the legacy locale/system rule (see resolve24h). */
        val timeFormatPreference: TimeFormatPreference = TimeFormatPreference.SYSTEM,
        val trackingMode: TrackingMode = TrackingMode.ACCELEROMETER,
        /** One-time notice shown: the mic hears everyone in the room, not just the owner. */
        val bystanderNoticeShown: Boolean = false,
        /** Opt-in cold-start lock (biometric or device credential). Off by default. */
        val appLockEnabled: Boolean = false,
        /** Allow screenshots of Session Detail. Off by default; the backup screen stays blocked either way. */
        val allowSleepDetailScreenshots: Boolean = false,
        val selectedCaptchaTaskId: String = "math",
        val qrCodeValue: String? = null,
        val backupUri: String? = null,
        /** The screen shows a transient error when the user picks a backup directory that only grants temporary access. */
        val backupDirectoryError: String? = null,
        /**
         * Whether a recovery passphrase exists. Without one, backups can only be written in the
         * clear locally and off-device sync is skipped entirely, an upload encrypted with the
         * device-bound Keystore key would be unreadable exactly when it is needed.
         */
        val backupPassphraseSet: Boolean = false,
        /** The folder still holds the pre-naming plaintext `sleep_tracker.db`; warn, never delete. */
        val legacyPlaintextBackupPresent: Boolean = false,
        /** 1.12: when the last automatic backup succeeded, null until the first one does. */
        val lastBackupSuccessMillis: Long? = null,
        /** 1.12: why the last automatic backup failed, null after a success/skipped run. */
        val lastBackupError: String? = null,
        /** 1.12: how many automatic backups failed in a row; skipped runs leave it unchanged. */
        val consecutiveBackupFailures: Int = 0,
        // NAS
        val nasEnabled: Boolean = false,
        val nasHost: String = "",
        val nasPath: String = "/somn",
        val nasUsername: String = "",
        val nasProtocol: String = "WEBDAV",
        val nasPort: Int = 443,
        /** Explicit TLS choice for NAS uploads, on unless the user deliberately turns it off. */
        val nasUseHttps: Boolean = true,
        val nasTestResult: String? = null,
        // Health Connect
        val healthConnectEnabled: Boolean = false,
        val healthConnectStatus: HealthConnectStatus = HealthConnectStatus.UNAVAILABLE,
        /** 3.4: optional vitals/activity grant held separately from required sleep. */
        val healthConnectOptionalGranted: Boolean = false,
        /** 3.7: drift-aware consistency instead of fixed-clock scoring. */
        val freeRunningSchedule: Boolean = false,
        /** 4.12 D10: caffeine half-life profile inputs (the only two). */
        val caffeineSmoker: Boolean = false,
        val hormonalContraception: Boolean = false,
        /** HEALTH-04: completed sessions never written to Health Connect, unsynced or silently dedup-skipped. Only meaningful once healthConnectEnabled is true. */
        val healthConnectUnsyncedCount: Int = 0,
        /** Task 14 (AUDIO-01), off by default. Experimental YAMNet audio classification, gated so it can be A/B'd against the existing ZCR heuristic. Not accuracy-validated (AUDIO-02) or battery-soak-tested (AUDIO-03). */
        val yamnetClassificationEnabled: Boolean = false,
        /** App-wide haptics master switch + intensity, surfaced into state from DataStore. */
        val hapticsEnabled: Boolean = true,
        val hapticsIntensity: dev.vic41148.somn.core.domain.haptic.HapticsIntensity =
            dev.vic41148.somn.core.domain.haptic.HapticsIntensity.STANDARD
    )

    // (Declaration lives above the first init block, see there.)
    // Debounced because the ~30 init-block collectors fire as one burst on entry and every
    // update used to recompose this 900-line screen mid-animation, steady-state toggles
    // pick up a 50ms UI lag nobody can feel. Logic needing the freshest value reads
    // _settings directly.
    @OptIn(FlowPreview::class)
    val settings: StateFlow<SettingsState> = _settings
        .debounce(50)
        .stateIn(viewModelScope, SharingStarted.Eagerly, SettingsState())

    /** R5: profile for gating the menopause check-in entry (peri/meno stages only). */
    val userProfile = userProfileRepository.observeProfile()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** R5: completed menopause check-in answers, null until first done. */
    val menoAnswers = preferencesRepository.menoAnswers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun saveMenoAnswers(answers: List<Int>) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            preferencesRepository.saveMenoAnswers(answers)
            // Tell the screen the write actually landed so Save is not a silent no-op (K5/F8).
            _menoSaved.emit(Unit)
        }
    }

    private val _menoSaved = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val menoSaved: SharedFlow<Unit> = _menoSaved.asSharedFlow()

    private val _exportStatus = MutableStateFlow<String?>(null)
    val exportStatus: StateFlow<String?> = _exportStatus.asStateFlow()

    // The single most recent manual NAS sync job, so the UI can show queued/running/done
    // for that job rather than guessing among every historical tagged work request (K2/F4).
    private val _nasSyncWorkId = MutableStateFlow<java.util.UUID?>(null)
    val nasSyncWorkId: StateFlow<java.util.UUID?> = _nasSyncWorkId.asStateFlow()

    private val _clipDeletionStatus = MutableStateFlow<String?>(null)
    val clipDeletionStatus: StateFlow<String?> = _clipDeletionStatus.asStateFlow()

    // ---- YAMNet model download state (AUDIO-01) ----

    sealed interface YamnetModelState {
        data object Idle : YamnetModelState
        data object ConfirmingDownload : YamnetModelState
        data class Downloading(val progress: Float?) : YamnetModelState
        data class Error(val message: String) : YamnetModelState
        data object Ready : YamnetModelState
    }

    private val _yamnetModelState = MutableStateFlow<YamnetModelState>(YamnetModelState.Idle)
    val yamnetModelState: StateFlow<YamnetModelState> = _yamnetModelState.asStateFlow()

    /**
     * Consent-gated YAMNet toggle: enabling when the model is already on disk is immediate.
     * Otherwise it raises the download-consent dialog. Disabling always just flips the flag.
     */
    fun onYamnetToggle(enabled: Boolean) {
        if (!enabled) {
            viewModelScope.launch { preferencesRepository.updateYamnetClassificationEnabled(false) }
            _yamnetModelState.value = YamnetModelState.Idle
            return
        }
        viewModelScope.launch {
            preferencesRepository.updateYamnetClassificationEnabled(true)
            _yamnetModelState.value = if (yamnetModelRepository.isDownloaded()) {
                YamnetModelState.Ready
            } else {
                YamnetModelState.ConfirmingDownload
            }
        }
    }

    fun dismissYamnetModelDialog() {
        _yamnetModelState.value = if (yamnetModelRepository.isDownloaded()) {
            YamnetModelState.Ready
        } else {
            YamnetModelState.Idle
        }
        viewModelScope.launch { preferencesRepository.updateYamnetClassificationEnabled(false) }
    }

    fun confirmYamnetDownload() {
        _yamnetModelState.value = YamnetModelState.Downloading(progress = null)
        viewModelScope.launch {
            try {
                yamnetModelRepository.download { downloaded, total ->
                    _yamnetModelState.value = YamnetModelState.Downloading(
                        progress = if (total > 0) downloaded.toFloat() / total.toFloat() else null
                    )
                }
                _yamnetModelState.value = YamnetModelState.Ready
                preferencesRepository.updateYamnetClassificationEnabled(true)
            } catch (e: Exception) {
                _yamnetModelState.value = YamnetModelState.Error(e.message ?: "Unknown error")
            }
        }
    }

    // ---- Haptics (app-wide master switch + intensity) ----

    fun updateHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateHapticsEnabled(enabled) }
    }

    fun updateHapticsIntensity(intensity: dev.vic41148.somn.core.domain.haptic.HapticsIntensity) {
        viewModelScope.launch { preferencesRepository.updateHapticsIntensity(intensity) }
    }

    init {
        // Must run after _settings above is initialized: unlike the DataStore .collect{}
        // launches in the first init block (which always suspend on their first emission
        // before touching _settings.value), getStatus() can return synchronously via its
        // !isAvailable() early-return, calling this from the top init block would touch
        // _settings before its property initializer ran, on any device without Health Connect.
        refreshHealthConnectStatus()
    }

    fun updateSleepTarget(hours: Float) {
        _settings.value = _settings.value.copy(targetSleepHours = hours)
        viewModelScope.launch {
            val profile = userProfileRepository.getProfile() ?: return@launch
            userProfileRepository.saveProfile(profile.copy(targetSleepHours = hours))
        }
    }

    private fun saveProfileTransform(transform: (UserProfile) -> UserProfile) {
        viewModelScope.launch {
            val profile = userProfileRepository.getProfile() ?: return@launch
            userProfileRepository.saveProfile(transform(profile))
        }
    }

    fun updateDateOfBirth(date: LocalDate?) {
        _settings.value = _settings.value.copy(dateOfBirth = date)
        saveProfileTransform { it.copy(dateOfBirth = date) }
    }

    fun updateBiologicalSex(sex: BiologicalSex) {
        _settings.value = _settings.value.copy(biologicalSex = sex)
        saveProfileTransform { it.copy(biologicalSex = sex) }
    }

    fun updateLifeStage(stage: LifeStage) {
        _settings.value = _settings.value.copy(lifeStage = stage)
        saveProfileTransform { it.copy(lifeStage = stage) }
    }

    fun updateAdhdMode(enabled: Boolean) {
        _settings.value = _settings.value.copy(adhdMode = enabled)
        // Keep medicationTracking aligned with adhdMode (the onboarding rule):
        // flipping ADHD off in Settings must not orphan the Medication card via a
        // stale medicationTracking=true left over from onboarding.
        saveProfileTransform {
            it.copy(
                neurodivergentProfile = it.neurodivergentProfile.copy(
                    adhdMode = enabled,
                    medicationTracking = enabled
                )
            )
        }
    }

    fun updateAsdMode(enabled: Boolean) {
        _settings.value = _settings.value.copy(asdMode = enabled)
        saveProfileTransform { it.copy(neurodivergentProfile = it.neurodivergentProfile.copy(asdMode = enabled)) }
    }

    fun updateCycleLength(days: Int) {
        _settings.value = _settings.value.copy(cycleLength = days)
        saveProfileTransform { it.copy(cycleLength = days) }
    }

    fun updateLastPeriodStart(date: LocalDate?) {
        _settings.value = _settings.value.copy(lastPeriodStartDate = date)
        saveProfileTransform { it.copy(lastPeriodStartDate = date) }
    }

    fun updatePregnancyTrimester(trimester: Int?) {
        _settings.value = _settings.value.copy(pregnancyTrimester = trimester)
        saveProfileTransform { it.copy(pregnancyTrimester = trimester) }
    }

    fun updateOversleepThresholdMinutes(minutes: Int) {
        viewModelScope.launch { preferencesRepository.updateOversleepThresholdMinutes(minutes) }
    }

    fun updateWakeVerificationEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateWakeVerificationEnabled(enabled) }
    }

    fun updateWakeVerificationWindowSeconds(seconds: Int) {
        viewModelScope.launch { preferencesRepository.updateWakeVerificationWindowSeconds(seconds) }
    }

    fun updateSmartWakeMinMagnitude(magnitude: Float) {
        viewModelScope.launch { preferencesRepository.updateSmartWakeMinMagnitude(magnitude) }
    }

    fun updateSmartWakeEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateSmartWakeEnabled(enabled) }
    }

    fun updatePhonePlacement(placement: dev.vic41148.somn.core.domain.model.PhonePlacement) {
        viewModelScope.launch { preferencesRepository.updatePhonePlacement(placement) }
    }

    fun updateMicSensitivityOffsetDb(offsetDb: Float) {
        viewModelScope.launch { preferencesRepository.updateMicSensitivityOffsetDb(offsetDb) }
    }

    fun updateSaveAudioClips(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateSaveAudioClips(enabled) }
    }

    fun updateRecordTalkAnomalyClips(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateRecordTalkAnomalyClips(enabled) }
    }

    fun updateDockBubbleOnPress(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateDockBubbleOnPress(enabled) }
    }


    fun updateUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateUseDynamicColor(enabled) }
    }

    fun updateThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferencesRepository.updateThemeMode(mode) }
    }

    fun updateTimeFormatPreference(pref: TimeFormatPreference) {
        viewModelScope.launch { preferencesRepository.updateTimeFormatPreference(pref) }
    }

    fun updateShowReadinessCard(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowReadinessCard(enabled) }
    }

    fun updateShowHomeThisWeek(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowHomeThisWeek(enabled) }
    }

    fun updateShowHomeWeeklyRhythm(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowHomeWeeklyRhythm(enabled) }
    }

    fun updateShowHomeSleepDebt(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowHomeSleepDebt(enabled) }
    }

    fun updateShowHomeWindDown(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowHomeWindDown(enabled) }
    }

    fun updateShowHomeSmartAlarm(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowHomeSmartAlarm(enabled) }
    }

    fun updateShowHomeDiary(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowHomeDiary(enabled) }
    }

    /** R2: entering Rest Mode stamps now, leaving clears the boundary. */
    fun setRestMode(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setRestModeSince(
                if (enabled) System.currentTimeMillis() else null
            )
        }
    }

    /** Spec §6.6: the honest off-ramp for users who find any gamification counterproductive. */
    fun updateShowStreaksScores(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowStreaksScores(enabled) }
    }

    /** Session Detail screenshot opt-out. The backup screen ignores it and stays secured. */
    fun updateAllowSleepDetailScreenshots(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateAllowSleepDetailScreenshots(enabled) }
    }

    /** Wind-down nudge: on schedules the adaptive chain, off cancels it outright. */
    fun updateWindDownReminder(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updateWindDownReminder(enabled)
            if (enabled) windDownScheduler.schedule()
            else windDownScheduler.cancel()
        }
    }

    fun updateHemisphereOverride(override: HemisphereOverride) {
        viewModelScope.launch { preferencesRepository.updateHemisphereOverride(override) }
    }

    fun updateSnoreNudgeEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateSnoreNudgeEnabled(enabled) }
    }

    fun updateClipRetentionDays(days: Int) {
        viewModelScope.launch { preferencesRepository.updateClipRetentionDays(days) }
    }

    /** Immediately destroys every sleep-talk recording on disk, without waiting for retention. */
    fun deleteAllAudioClips() {
        viewModelScope.launch {
            _clipDeletionStatus.value = try {
                val deleted = sleepRepository.deleteAllAudioClips()
                "Deleted $deleted recording${if (deleted == 1) "" else "s"}"
            } catch (e: Exception) {
                "Failed to delete recordings: ${e.message}"
            }
        }
    }

    fun clearClipDeletionStatus() {
        _clipDeletionStatus.value = null
    }

    /** R2 per-category purge: forgets every habit log. Standalone table, no cascades. */
    fun purgeHabitLogs() {
        viewModelScope.launch {
            _clipDeletionStatus.value = try {
                habitLogRepository.clearAll()
                "Cleared all habit logs"
            } catch (e: Exception) {
                "Failed to clear habit logs: ${e.message}"
            }
        }
    }

    /**
     * R2 per-category purge: deletes completed sessions older than 90 days through the
     * same [SleepRepository.deleteSession] path as single deletes, so clips, audio rows,
     * epochs, vitals and tags all follow their normal cleanup, no orphans.
     */
    fun purgeOldSessions() {
        viewModelScope.launch {
            _clipDeletionStatus.value = try {
                val cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
                val deleted = sleepRepository.deleteSessionsOlderThan(cutoff)
                "Deleted $deleted session${if (deleted == 1) "" else "s"} older than 90 days"
            } catch (e: Exception) {
                "Failed to delete old sessions: ${e.message}"
            }
        }
    }

    /**
     * Full wipe: all sessions, habits, tags, clips, and preferences. Clearing preferences
     * last means onboarding shows again on next launch, a wiped app restarts as a fresh
     * install, which is the honest behavior, not a half-logged-in limbo.
     */
    fun wipeEverything(context: Context? = null) {
        viewModelScope.launch {
            _clipDeletionStatus.value = try {
                // Stop any active SleepTrackingService cleanly without finalization so it
                // cannot write epochs or complete a session on top of the wipe.
                context?.let { ctx ->
                    runCatching {
                        ctx.startService(
                            android.content.Intent().setClassName(
                                ctx.packageName,
                                "dev.vic41148.somn.feature.tracking.service.SleepTrackingService"
                            ).apply {
                                action = "dev.vic41148.somn.action.STOP_TRACKING"
                                putExtra("dev.vic41148.somn.extra.FINALIZE_ON_STOP", false)
                            }
                        )
                    }
                }
                // P1-4: give the stop intent a bounded moment to actually reach IDLE
                // before clearing tables under the still-running writer. The wait is
                // capped so a wedged service cannot block the wipe forever.
                var idleWaited = 0
                while (dev.vic41148.somn.feature.tracking.service.SleepTrackingService.trackingState.value !=
                    dev.vic41148.somn.feature.tracking.service.TrackingState.IDLE &&
                    idleWaited < 20
                ) {
                    kotlinx.coroutines.delay(100)
                    idleWaited++
                }
                // Run the entire wipe NonCancellable so deleting user_profile (which triggers
                // NavHost to swap to onboarding and clear this ViewModelStore) cannot abort
                // backup-file sweeping or preferencesRepository.clearAll() mid-flight (F-29).
                var fullyDeleted = true
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // Cancel armed alarms while their rows still exist (F-X5): AlarmManager
                    // PendingIntents are OS-held and survive a tables-only wipe.
                    if (!sleepRepository.cancelAllAlarms(alarmScheduler)) fullyDeleted = false
                    windDownScheduler.cancel()
                    // Tables first, files last (F-X1/X4): deleteAllData hops to IO itself,
                    // and the app-storage sweep runs only once the wipe has succeeded.
                    // The whole clear runs under the backup lock so an in-flight backup
                    // cannot export a half-wiped database (or prune during the sweep).
                    backupRepository.withBackupLock {
                        sleepRepository.deleteAllData()
                        if (!backupRepository.deleteAppStorageBackupCopies()) fullyDeleted = false
                        context?.let { ctx ->
                            if (!dev.vic41148.somn.core.data.diagnostics.SensingDiagnosticLogStore.deleteAll(ctx)) {
                                fullyDeleted = false
                            }
                        }
                        preferencesRepository.clearAll()
                    }
                }
                if (fullyDeleted) {
                    "All data deleted"
                } else {
                    "All data deleted, but some alarms or backup files could not be " +
                        "removed from this device. Check Storage in system Settings."
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                "Failed to delete data: ${e.message}"
            }
        }
    }

    fun updateTrackingMode(mode: TrackingMode) {
        viewModelScope.launch {
            preferencesRepository.updateTrackingMode(mode)
        }
    }

    fun dismissBystanderNotice() {
        viewModelScope.launch {
            preferencesRepository.updateBystanderNoticeShown(true)
        }
    }

    fun updateAppLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updateAppLockEnabled(enabled)
        }
    }

    fun updateCaptchaTask(taskId: String) {
        viewModelScope.launch {
            preferencesRepository.updateSelectedCaptchaTask(taskId)
        }
    }

    fun updateQRCodeValue(value: String) {
        viewModelScope.launch {
            preferencesRepository.updateQrCodeValue(value)
        }
    }

    fun updateBackupUri(uri: String) {
        viewModelScope.launch {
            preferencesRepository.updateBackupUri(uri)
        }
    }

    fun updateBackupUriError(message: String) {
        _settings.value = _settings.value.copy(backupDirectoryError = message)
    }

    /**
     * Generates a recovery key and surfaces it once for the user to record. It is
     * deliberately NOT stored yet (F-B4): [confirmRecoveryKey] persists it only
     * after the user confirms they saved it, so dismissing the dialog leaves any
     * existing key active. Replacing an existing key leaves older backups readable
     * only by the old key, so the UI must confirm first.
     */
    fun generateRecoveryKey() {
        viewModelScope.launch {
            val key = portableCrypto.generateRecoveryKey()
            pendingRecoveryKey.offer(key)
            _newRecoveryKey.value = key
        }
    }

    /**
     * Lets the user supply their own passphrase instead of a generated key. Custom input must
     * reach zxcvbn score 3 ("safely unguessable"), a backup passphrase guards every night of
     * sleep data, so "1234" failing loudly here is the feature working.
     */
    fun setRecoveryPassphrase(passphrase: String) {
        viewModelScope.launch {
            if (passphrase.isBlank()) {
                _exportStatus.value = "Recovery passphrase cannot be empty"
                return@launch
            }
            val score = withContext(Dispatchers.Default) {
                runCatching { com.nulabinc.zxcvbn.Zxcvbn().measure(passphrase).score }.getOrDefault(0)
            }
            if (score < 3) {
                _exportStatus.value = "That passphrase is too weak. Use a longer, less predictable one."
                return@launch
            }
            preferencesRepository.updateBackupPassphrase(passphrase)
            _exportStatus.value = "Recovery passphrase saved"
        }
    }

    /** The user confirmed they saved the shown key: it becomes the active passphrase (F-B4). */
    fun confirmRecoveryKey() {
        val key = pendingRecoveryKey.confirmActivation() ?: return
        _newRecoveryKey.value = null
        viewModelScope.launch {
            preferencesRepository.updateBackupPassphrase(key)
            _exportStatus.value = "Recovery key saved"
        }
    }

    /** Dialog dismissed without saving: the pending key is abandoned, nothing stored (F-B4). */
    fun dismissRecoveryKey() {
        pendingRecoveryKey.abandon()
        _newRecoveryKey.value = null
    }

    /** Adopts the restore key as the recovery passphrase (F-R4); only now is it persisted. */
    fun confirmAdoptRestoreKey() {
        val key = _adoptRestoreKeyOffer.value ?: return
        // RV-M5: persist FIRST and clear the offer only afterwards — the forced
        // restart dialog is gated on the offer being gone, so clearing it first
        // would let a fast Restart tap kill the process before the write commits.
        viewModelScope.launch {
            preferencesRepository.updateBackupPassphrase(key)
            _adoptRestoreKeyOffer.value = null
            _exportStatus.value = "Recovery key saved"
        }
    }

    fun dismissAdoptRestoreKey() {
        _adoptRestoreKeyOffer.value = null
    }

    /**
     * Adopts a recovery key the user already holds (F-R1), but only after it proves
     * itself against a backup they choose: a mistyped key must never become the active
     * passphrase, or every future backup would be encrypted behind a key nobody holds.
     */
    fun adoptExistingRecoveryKey(backupUri: android.net.Uri, passphrase: String) {
        viewModelScope.launch {
            _exportStatus.value = "Verifying recovery key..."
            // Persist the exact form that opened the envelope (normalized when the typed
            // variant only matched after normalization), never the raw typed text: later
            // backups must stay openable with the canonical written key.
            val winning = backupRepository.verifyPassphraseAgainstBackup(backupUri, passphrase)
            if (winning != null) {
                preferencesRepository.updateBackupPassphrase(winning)
                _exportStatus.value = "Recovery key saved"
            } else {
                _exportStatus.value = "That key does not open the selected backup"
            }
        }
    }

    /**
     * Writes the just-shown recovery key to a user-picked file. The key is the only way to
     * open encrypted backups; until now it existed only on screen (K/F10).
     */
    fun saveRecoveryKeyToFile(context: Context, uri: android.net.Uri) {
        val key = pendingRecoveryKey.peek() ?: run {
            _exportStatus.value = "Recovery key is no longer available. Generate a new one."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val text = buildString {
                appendLine("Somn recovery key")
                appendLine()
                appendLine(key)
                appendLine()
                appendLine("Keep this file somewhere safe. Anyone with this key can read your")
                appendLine("encrypted Somn backups. Without it the backups cannot be opened.")
            }
            val ok = try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                } != null
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to write recovery key file", e)
                false
            }
            if (ok) {
                // Saved to file: only now does the key become the active passphrase (F-B4).
                pendingRecoveryKey.confirmActivation()?.let { activated ->
                    preferencesRepository.updateBackupPassphrase(activated)
                }
                _newRecoveryKey.value = null
            }
            _exportStatus.value = if (ok) {
                "Recovery key saved to file"
            } else {
                "Could not save the recovery key file"
            }
        }
    }

    /**
     * Restores the database from [uri]. [passphrase] is required for encrypted backups. Leave null
     * for a plaintext one. On success the caller must restart the app, Room still holds the old file.
     */
    fun restoreDatabase(
        uri: android.net.Uri,
        passphrase: String?,
        safetyCopyDestinationUri: android.net.Uri? = null,
        context: Context? = null
    ) {
        viewModelScope.launch {
            _lastRestoreError.value = null
            // 1.10: never close Room while tracking may still write epochs into it.
            // Refuse with a localized message (English fallback without a context);
            // the live database and the pending retry stay untouched.
            if (restoreBlockedByTracking(
                    dev.vic41148.somn.feature.tracking.service.SleepTrackingService.trackingState.value
                )
            ) {
                val message = context?.getString(R.string.restore_blocked_tracking_active)
                    ?: "Stop sleep tracking before restoring a backup."
                _exportStatus.value = message
                _lastRestoreError.value = message
                return@launch
            }
            _exportStatus.value = "Restoring..."
            when (val result = backupRepository.restoreDatabase(
                uri, passphrase, safetyCopyDestinationUri
            )) {
                is BackupRepository.RestoreResult.SuccessRestartRequired -> {
                    pendingRestoreRetry.clear()
                    _needsSafetyCopyDestination.value = false
                    // Adopt the resolved form that opened the envelope, not the raw typed
                    // variant: future backups must open with the canonical written key.
                    val adoptKey = result.resolvedPassphrase ?: passphrase
                    if (shouldOfferAdoptedRestoreKey(
                            result.usedPassphrase,
                            adoptKey,
                            preferencesRepository.getBackupPassphrase()
                        )
                    ) {
                        _adoptRestoreKeyOffer.value = adoptKey
                    }
                    _exportStatus.value = buildString {
                        append("Restore complete. Restart Somn to load it.")
                        result.preRestoreSnapshot?.let {
                            append(" Previous data saved to ")
                            append(it)
                            append(".")
                        }
                    }
                    _restartRequired.value = true
                }
                BackupRepository.RestoreResult.NeedsSafetyCopyDestination -> {
                    // Nothing was changed (F-R2): remember this attempt so picking a
                    // safety-copy file retries the same restore with that destination.
                    pendingRestoreRetry.store(uri.toString(), passphrase)
                    _needsSafetyCopyDestination.value = true
                    _exportStatus.value = null
                }
                is BackupRepository.RestoreResult.Failure -> {
                    pendingRestoreRetry.clear()
                    _needsSafetyCopyDestination.value = false
                    _exportStatus.value = "Restore failed: ${result.message}"
                    _lastRestoreError.value = result.message
                    if (restoreRequiresRestart(result)) {
                        _restartRequired.value = true
                    }
                }
            }
        }
    }

    /** Retries the paused restore with the user-chosen safety-copy file (F-R2). */
    fun onSafetyCopyDestinationChosen(destinationUri: android.net.Uri, context: Context? = null) {
        val attempt = pendingRestoreRetry.consume() ?: return
        _needsSafetyCopyDestination.value = false
        restoreDatabase(
            android.net.Uri.parse(attempt.uri),
            attempt.passphrase,
            destinationUri,
            context
        )
    }

    /** Abandons the paused restore; the database was never touched (F-R2). */
    fun cancelPendingRestore() {
        pendingRestoreRetry.clear()
        _needsSafetyCopyDestination.value = false
    }

    fun performManualBackup() {
        viewModelScope.launch {
            _exportStatus.value = "Backing up..."
            try {
                _exportStatus.value = when (val result = backupRepository.performSilentBackup()) {
                    is BackupRepository.BackupResult.Success -> "Backup successful!"
                    is BackupRepository.BackupResult.NoTarget -> "Backup failed: no backup folder selected"
                    is BackupRepository.BackupResult.SkippedEmpty -> "No data to back up yet"
                    is BackupRepository.BackupResult.Failure ->
                        "Backup failed: ${result.message}"
                }
            } catch (e: Exception) {
                _exportStatus.value = "Backup failed: ${e.message}"
            }
        }
    }

    /**
     * CSV export through Storage Access Framework: the user picks the destination, so no
     * cache copy ever exists to leak or linger. Also deletes the pre-SAF cache exports so
     * older installs do not keep one lying around.
     */
    fun exportCsvTo(context: Context, uri: android.net.Uri) {
        viewModelScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val sessions = sleepRepository.getAllCompletedSessions()
                    val epochIds = sleepRepository.getSessionIdsWithEpochs()
                    val csv = exportCsv(sessions, sessionIdsWithEpochs = epochIds)
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(csv.toByteArray(Charsets.UTF_8))
                    } ?: error("Could not open the destination")
                    deleteLegacyCacheExports(context)
                }
                _exportStatus.value = "Export saved."
            } catch (e: Exception) {
                _exportStatus.value = "Export failed: ${e.message}"
            }
        }
    }

    // ── Data Portability (DATA-01/02) ───────────────────────────────

    private val _importStatus = MutableStateFlow<String?>(null)
    val importStatus: StateFlow<String?> = _importStatus.asStateFlow()

    /** Localized importer warnings (F-R9), shown in a dialog until dismissed. */
    private val _importWarnings = MutableStateFlow<List<String>>(emptyList())
    val importWarnings: StateFlow<List<String>> = _importWarnings.asStateFlow()

    fun clearImportWarnings() {
        _importWarnings.value = emptyList()
    }

    /** DATA-01: full-fidelity JSON alongside the existing flat CSV, written to a user-picked file. */
    fun exportAllDataZipTo(context: Context, uri: android.net.Uri) {
        viewModelScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val sessions = sleepRepository.getAllCompletedSessions()
                    val epochIds = sleepRepository.getSessionIdsWithEpochs()
                    val csv = exportCsv(sessions, sessionIdsWithEpochs = epochIds)
                    val json = exportJson(sessions, sessionIdsWithEpochs = epochIds)

                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        java.util.zip.ZipOutputStream(out).use { zip ->
                            zip.putNextEntry(java.util.zip.ZipEntry("sleep_data_export.csv"))
                            zip.write(csv.toByteArray(Charsets.UTF_8))
                            zip.closeEntry()

                            zip.putNextEntry(java.util.zip.ZipEntry("sleep_data_export.json"))
                            zip.write(json.toByteArray(Charsets.UTF_8))
                            zip.closeEntry()
                        }
                    } ?: error("Could not open the destination")
                    deleteLegacyCacheExports(context)
                }
                _exportStatus.value = "Export saved."
            } catch (e: Exception) {
                _exportStatus.value = "Export failed: ${e.message}"
            }
        }
    }

    /**
     * 4.9: clinician packet ZIP (sessions/epochs/audio_events/quality CSVs) to a
     * user-picked file. Epochs and audio rows load per session on IO; the CSV
     * shape itself is the pure ExportClinicianPacketUseCase, unit-tested.
     */
    fun exportClinicianZipTo(context: Context, uri: android.net.Uri) {
        viewModelScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val sessions = sleepRepository.getAllCompletedSessions()
                    val epochsBySessionId = sessions.associate { it.id to sleepRepository.getEpochs(it.id) }
                    val audioBySessionId = sessions.associate { it.id to sleepRepository.getAudioEvents(it.id) }
                    val bytes = ExportClinicianPacketUseCase()
                        .build(sessions, epochsBySessionId, audioBySessionId)
                        .toZipBytes()
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(bytes)
                    } ?: error("Could not open the destination")
                }
                _exportStatus.value = context.getString(R.string.clinician_zip_saved)
            } catch (e: Exception) {
                _exportStatus.value = context.getString(R.string.clinician_zip_failed, e.message ?: "")
            }
        }
    }

    /** One-way cleanup of the pre-SAF share flow's cache files. */
    private fun deleteLegacyCacheExports(context: Context) {
        File(context.cacheDir, "sleep_data_export.csv").delete()
        File(context.cacheDir, "somn_export.zip").delete()
    }

    /**
     * DATA-02: reads the picked Sleep as Android `sleep-export.csv`, parses it, and persists
     * every row the parser could confidently map as its own completed session. Best-effort and
     * lossy by design (see [ImportSleepAsAndroidUseCase] doc), the result summary always
     * reports what was skipped rather than silently dropping rows.
     */
    fun importSleepAsAndroidFile(context: Context, uri: android.net.Uri) {
        viewModelScope.launch {
            _importStatus.value = "Importing..."
            try {
                val summary = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val result = context.contentResolver.openInputStream(uri)?.use { stream ->
                        BoundedInputStream(stream, MAX_STREAMING_CSV_IMPORT_BYTES)
                            .bufferedReader(Charsets.UTF_8)
                            .use { reader -> importSleepAsAndroid(reader) }
                    } ?: return@withContext "Import failed: couldn't read the selected file."
                    _importWarnings.value = result.warnings.map { warning ->
                        warning.localizedImportWarning(context)
                    }

                    // Score imported sessions with current user profile context (F-35);
                    // existing sessions already in the DB stay untouched.
                    val profile = userProfileRepository.getProfile()
                    val cyclePhase = userProfileRepository.getCurrentCyclePhase()
                    val scored = result.sessions.map { session ->
                        session.copy(
                            sleepScore = calculateScore.scoreForSession(
                                session = session,
                                profile = profile,
                                efficiencyAndStagesEstimated = dev.vic41148.somn.core.domain.usecase.scoreIncludesEfficiencyAndStages(session, emptyList()),
                                cyclePhase = cyclePhase
                            )
                        )
                    }
                    var importedCount = 0
                    var duplicateCount = 0
                    sleepRepository.inTransaction {
                        val existing = sleepRepository.getCompletedSessionRanges()
                        val filtered = filterDuplicateSessions(scored, existing)
                        duplicateCount = filtered.duplicateCount
                        for (session in filtered.sessions) {
                            val newId = sleepRepository.createSession(
                                session.startTimeMillis,
                                session.timezoneId,
                                session.sessionType
                            )
                            sleepRepository.completeSession(session.copy(id = newId))
                            importedCount++
                        }
                    }

                    buildString {
                        append("Imported $importedCount session(s).")
                        if (duplicateCount > 0) {
                            append(" $duplicateCount duplicate session(s) skipped.")
                        }
                        if (result.skippedRowCount > 0) {
                            append(" ${result.skippedRowCount} row(s) skipped due to invalid or missing timestamps.")
                        }
                    }
                }
                _importStatus.value = summary
            } catch (e: Exception) {
                _importStatus.value = "Import failed: ${e.message}"
            }
        }
    }

    fun clearImportStatus() {
        _importStatus.value = null
    }

    // A StateFlow does not re-emit an equal value, so without clearing, a second identical
    // action result never reaches the snackbar (K2/F3).
    fun clearExportStatus() {
        _exportStatus.value = null
    }

    fun clearNasTestResult() {
        _settings.value = _settings.value.copy(nasTestResult = null)
    }

    // ── NAS ──────────────────────────────────────────────────────────

    fun updateNasEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateNasEnabled(enabled) }
    }

    fun updateNasHost(host: String) {
        viewModelScope.launch { preferencesRepository.updateNasHost(host) }
    }

    fun updateNasPath(path: String) {
        viewModelScope.launch { preferencesRepository.updateNasPath(path) }
    }

    fun updateNasUsername(username: String) {
        viewModelScope.launch { preferencesRepository.updateNasUsername(username) }
    }

    /** REL-06: password is write-only here, never round-tripped back into [settings] state.
     *  Blank inputs are ignored: the field says "leave blank to keep existing", and the
     *  per-keystroke writes would otherwise store an empty password the moment the user
     *  cleared the field after typing. */
    fun updateNasPassword(password: String) {
        if (password.isBlank()) return
        viewModelScope.launch { preferencesRepository.updateNasPassword(password) }
    }

    fun updateNasProtocol(protocol: String) {
        viewModelScope.launch { preferencesRepository.updateNasProtocol(protocol) }
    }

    fun updateNasPort(port: Int) {
        viewModelScope.launch { preferencesRepository.updateNasPort(port) }
    }

    fun updateNasUseHttps(useHttps: Boolean) {
        viewModelScope.launch { preferencesRepository.updateNasUseHttps(useHttps) }
    }

    fun testNasConnection(context: Context? = null) {
        viewModelScope.launch {
            _settings.value = _settings.value.copy(nasTestResult = "Testing...")
            val s = _settings.value
            val config = NasConfig(
                host = s.nasHost,
                path = s.nasPath,
                username = s.nasUsername,
                protocol = try { NasProtocol.valueOf(s.nasProtocol) } catch (_: Exception) { NasProtocol.WEBDAV },
                port = s.nasPort,
                isEnabled = true,
                useHttps = s.nasUseHttps
            )
            val result = nasClient.testConnection(config)
            _settings.value = _settings.value.copy(
                nasTestResult = nasTestMessage(result, s.nasUseHttps, context)
            )
        }
    }

    /**
     * 1.11: the probe reports which stage failed (auth, folder creation, upload,
     * read-back, verification, cleanup) so the message can name it. Localized via
     * strings when a context is present; stages without an HTTP code fall back to
     * the plain connection failure instead of inventing one.
     */
    private fun nasTestMessage(
        result: NasTestResult,
        useHttps: Boolean,
        context: Context?
    ): String {
        fun text(resId: Int, vararg args: Any): String =
            context?.getString(resId, *args) ?: fallbackText(result, useHttps)
        return when (result) {
            NasTestResult.Success -> context?.getString(R.string.nas_test_connected) ?: "Connected"
            is NasTestResult.Failure -> when (result.stage) {
                NasTestResult.Stage.VERIFY -> text(R.string.nas_test_failed_verify)
                NasTestResult.Stage.AUTH ->
                    result.httpCode?.let { text(R.string.nas_test_failed_auth, it) }
                        ?: text(R.string.nas_test_failed_connection)
                NasTestResult.Stage.MKCOL ->
                    result.httpCode?.let { text(R.string.nas_test_failed_mkcol, it) }
                        ?: text(R.string.nas_test_failed_connection)
                NasTestResult.Stage.PUT ->
                    result.httpCode?.let { text(R.string.nas_test_failed_put, it) }
                        ?: text(R.string.nas_test_failed_connection)
                NasTestResult.Stage.GET ->
                    result.httpCode?.let { text(R.string.nas_test_failed_get, it) }
                        ?: text(R.string.nas_test_failed_connection)
                NasTestResult.Stage.DELETE ->
                    result.httpCode?.let { text(R.string.nas_test_failed_delete, it) }
                        ?: text(R.string.nas_test_failed_connection)
                NasTestResult.Stage.CONNECTION ->
                    if (!useHttps) {
                        text(R.string.nas_test_failed_cleartext)
                    } else {
                        text(R.string.nas_test_failed_connection)
                    }
            }
        }
    }

    private fun fallbackText(result: NasTestResult, useHttps: Boolean): String {
        // No context (background callers): keep the stage and code visible in English.
        if (result !is NasTestResult.Failure) return "Connected"
        val code = result.httpCode?.let { " (HTTP $it)" } ?: ""
        return when (result.stage) {
            NasTestResult.Stage.CONNECTION ->
                if (!useHttps) {
                    "Connection failed. Android blocks unencrypted HTTP. Turn HTTPS on."
                } else {
                    "Connection failed$code"
                }
            NasTestResult.Stage.VERIFY ->
                "Connection failed: the test file read back differently than it was written"
            else -> "Connection failed at ${result.stage.name.lowercase()}$code"
        }
    }

    fun triggerNasSync(context: Context) {
        val workId = NasSyncWorker.enqueue(
            context = context,
            policy = androidx.work.ExistingWorkPolicy.REPLACE
        )
        _nasSyncWorkId.value = workId
        _exportStatus.value = "NAS sync queued"
    }

    // ── Health Connect (HEALTH-01..04) ──────────────────────────────

    /** Permission sets + launcher contract for the settings screen's `rememberLauncherForActivityResult`. */
    val healthConnectRequiredPermissions get() = healthConnectRepository.requiredPermissions
    val healthConnectOptionalPermissions get() = healthConnectRepository.optionalVitalsPermissions
    fun healthConnectPermissionsContract() = healthConnectRepository.permissionsContract()

    fun updateHealthConnectEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateHealthConnectEnabled(enabled) }
    }

    fun updateFreeRunningSchedule(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateFreeRunningSchedule(enabled) }
    }

    fun updateCaffeineSmoker(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateCaffeineSmoker(enabled) }
    }

    fun updateHormonalContraception(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateHormonalContraception(enabled) }
    }

    // ── YAMNet audio classification (Task 14, AUDIO-01) ─────────────

    fun updateYamnetClassificationEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateYamnetClassificationEnabled(enabled) }
    }

    /**
     * HEALTH-03: called on screen resume and right after the permission sheet returns, never cached.
     *
     * Deliberately exception-proof: this runs on Dispatchers.Main.immediate during ViewModel
     * construction (the init block), so an unexpected platform error from the Health Connect SDK
     * (service unresponsive, provider mid-update, etc.) must degrade to UNAVAILABLE instead of
     * escaping the coroutine and crashing the whole app the moment Settings opens.
     */
    fun refreshHealthConnectStatus() {
        viewModelScope.launch {
            val status = try {
                healthConnectRepository.getStatus()
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to query Health Connect status", e)
                HealthConnectStatus.UNAVAILABLE
            }
            val optionalGranted = try {
                healthConnectRepository.hasOptionalVitalsPermissions()
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to query Health Connect vitals grant", e)
                false
            }
            _settings.value = _settings.value.copy(
                healthConnectStatus = status,
                healthConnectOptionalGranted = optionalGranted
            )
        }
    }
}

/** F-R9: importer warning kinds become localized sentences here, at the UI layer. */
private fun ImportWarning.localizedImportWarning(context: Context): String = when (this) {
    ImportWarning.EmptyFile -> context.getString(R.string.import_warning_empty_file)
    ImportWarning.MissingFromToColumns ->
        context.getString(R.string.import_warning_missing_columns)
    is ImportWarning.SkippedRows ->
        context.getString(R.string.import_warning_skipped_rows, count)
    is ImportWarning.UnparseableRow ->
        context.getString(R.string.import_warning_unparseable_row, rowNumber)
    is ImportWarning.RepeatedHeaderRows ->
        context.getString(R.string.import_warning_repeated_headers, count)
}

/**
 * Collects [flow], delivering every value to [onEmit], and swallows any stream failure via
 * [onFailure] instead of letting it escape, a corrupted DataStore file or unexpected Room error
 * must degrade to "keep the last known value" rather than crash the app the moment Settings
 * opens. Cancellation is always rethrown (never reported as a failure): viewModelScope
 * cancellation on ViewModel clear is normal teardown.
 *
 * Extracted out of SettingsViewModel.collectInto as a pure suspend function so the guard
 * semantics are unit-testable without constructing the ViewModel's dependency graph.
 */
internal suspend fun <T> guardedCollect(
    flow: Flow<T>,
    onEmit: (T) -> Unit,
    onFailure: (Exception) -> Unit
) {
    try {
        flow.collect(onEmit)
    } catch (e: CancellationException) {
        // viewModelScope cancellation on ViewModel clear, propagate, never log as a failure.
        throw e
    } catch (e: Exception) {
        onFailure(e)
    }
}
