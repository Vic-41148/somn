package dev.vic41148.somn.app.updates

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.vic41148.somn.core.data.backup.PreUpdateBackupFiles
import dev.vic41148.somn.core.data.repository.BackupRepository
import dev.vic41148.somn.core.data.repository.SleepRepository
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.data.update.UpdateBackupStore
import dev.vic41148.somn.core.domain.haptic.HapticsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * What a restore-prompt outcome does to the backup file and the prompt-shown flag
 * (F-U2/F-U3). Only a verified successful restore deletes the file and marks the
 * prompt shown. Declining ("Not now", outside tap, Back) and every failure keep
 * both, so the offer returns next launch instead of stranding the only backup.
 * NeedsSafetyCopyDestination changed nothing on disk, so it also keeps both.
 */
internal data class UpdateRestoreOutcome(
    val deleteOfferFile: Boolean,
    val markPromptShown: Boolean,
    val clearOffer: Boolean,
    val restartRequired: Boolean
)

internal fun updateRestoreOutcomeFor(
    result: BackupRepository.RestoreResult
): UpdateRestoreOutcome = when (result) {
    is BackupRepository.RestoreResult.SuccessRestartRequired ->
        UpdateRestoreOutcome(
            deleteOfferFile = true,
            markPromptShown = true,
            clearOffer = true,
            restartRequired = true
        )
    BackupRepository.RestoreResult.NeedsSafetyCopyDestination ->
        UpdateRestoreOutcome(
            deleteOfferFile = false,
            markPromptShown = false,
            clearOffer = true,
            restartRequired = false
        )
    is BackupRepository.RestoreResult.Failure ->
        UpdateRestoreOutcome(
            deleteOfferFile = false,
            markPromptShown = false,
            clearOffer = result.databaseClosed,
            restartRequired = result.databaseClosed
        )
}

internal fun declineUpdateRestoreOutcome(): UpdateRestoreOutcome = UpdateRestoreOutcome(
    deleteOfferFile = false,
    markPromptShown = false,
    clearOffer = true,
    restartRequired = false
)

/**
 * The post-update/reinstall "we found a backup from before" prompt. The pre-update
 * backup is a real portable database snapshot, restored through the standard
 * database restore (F-U1). The backup file is deleted only after a verified
 * successful restore: declining ("Not now", dismiss, Back) or a failed restore
 * keeps it for the next launch (F-U2/F-U3). The prompt-shown flag is set only on
 * success, so answers are never recorded over a still-needed backup.
 */
@HiltViewModel
class UpdateRestoreViewModel @Inject constructor(
    private val preferencesRepository: SomnPreferencesRepository,
    private val updateBackupStore: UpdateBackupStore,
    private val sleepRepository: SleepRepository,
    private val backupRepository: BackupRepository,
    private val hapticsManager: HapticsManager
) : ViewModel() {

    data class RestoreOffer(val name: String, val file: File)

    private val _offer = MutableStateFlow<RestoreOffer?>(null)
    val offer: StateFlow<RestoreOffer?> = _offer.asStateFlow()

    private val _restoring = MutableStateFlow(false)
    val restoring: StateFlow<Boolean> = _restoring.asStateFlow()

    private val _resultMessage = MutableStateFlow<String?>(null)
    val resultMessage: StateFlow<String?> = _resultMessage.asStateFlow()

    /** True when the offered backup is encrypted and no stored key can open it yet. */
    private val _needsPassphrase = MutableStateFlow(false)
    val needsPassphrase: StateFlow<Boolean> = _needsPassphrase.asStateFlow()

    /** True after a swap (or a failure past the close) that requires a process restart. */
    private val _restartRequired = MutableStateFlow(false)
    val restartRequired: StateFlow<Boolean> = _restartRequired.asStateFlow()

    private var started = false

    fun checkForBackup() {
        if (started) return
        started = true
        viewModelScope.launch {
            if (preferencesRepository.updateRestorePromptShown.first()) return@launch
            // Any user data — not just sessions — suppresses the offer: this prompt
            // has no safety-copy destination picker, so restoring over alarms/tags
            // would dead-end in NeedsSafetyCopyDestination. A failed probe counts
            // as "has data" (never offer over a database we could not inspect).
            val nowHasData = runCatching { backupRepository.hasUserData() }
                .getOrDefault(true)
            if (nowHasData) return@launch
            val backup = updateBackupStore.findLatestPreUpdateBackup() ?: return@launch
            _offer.value = RestoreOffer(backup.name, backup.file)
        }
    }

    fun restore(offer: RestoreOffer, enteredPassphrase: String? = null) {
        if (_restoring.value) return
        _restoring.value = true
        _resultMessage.value = null
        viewModelScope.launch {
            val encrypted = offer.file.name.endsWith(".enc", ignoreCase = true)
            val effectivePassphrase = enteredPassphrase?.takeIf { it.isNotBlank() }
                ?: preferencesRepository.getBackupPassphrase()?.takeIf { it.isNotBlank() }
            if (encrypted && effectivePassphrase.isNullOrBlank()) {
                _needsPassphrase.value = true
                _restoring.value = false
                return@launch
            }
            val result = backupRepository.restoreDatabase(
                Uri.fromFile(offer.file),
                if (encrypted) effectivePassphrase else null
            )
            _restoring.value = false
            val outcome = updateRestoreOutcomeFor(result)
            when (result) {
                is BackupRepository.RestoreResult.SuccessRestartRequired -> {
                    hapticsManager.backgroundComplete()
                    _needsPassphrase.value = false
                    // RV-M5: adopt the key that opened this restore (when it differs from
                    // the stored one) BEFORE showing the result, so the restart it
                    // demands can never strand future backups in plaintext. Persist the
                    // resolved winning form, not the raw typed variant: a normalized
                    // match must store the canonical key the user holds on paper.
                    // P2-16: the database is already swapped — every side effect below
                    // is best-effort on its own, so none of them can throw past this
                    // point and strand the user without the restart-required result.
                    runCatching {
                        val resolvedPassphrase = result.resolvedPassphrase
                        if (encrypted && result.usedPassphrase &&
                            !resolvedPassphrase.isNullOrBlank() &&
                            resolvedPassphrase != preferencesRepository.getBackupPassphrase()
                        ) {
                            preferencesRepository.updateBackupPassphrase(resolvedPassphrase)
                        }
                    }
                    // RV-M3: the offer file may be deleted only after a verified
                    // successful restore — never on failure or decline.
                    runCatching {
                        if (outcome.deleteOfferFile &&
                            PreUpdateBackupFiles.shouldDeleteAfterRestore(true)
                        ) {
                            offer.file.delete()
                        }
                    }
                    if (outcome.markPromptShown) {
                        runCatching { preferencesRepository.updateUpdateRestorePromptShown(true) }
                    }
                    _offer.value = if (outcome.clearOffer) null else _offer.value
                    _restartRequired.value = outcome.restartRequired
                    _resultMessage.value =
                        "Restored from ${offer.name}. Restart Somn to load the restored data."
                }
                BackupRepository.RestoreResult.NeedsSafetyCopyDestination -> {
                    hapticsManager.reject()
                    _offer.value = if (outcome.clearOffer) null else _offer.value
                    _resultMessage.value =
                        "Nothing was restored: Somn needs somewhere to save a safety " +
                            "copy of the current data first. Your backup is kept."
                }
                is BackupRepository.RestoreResult.Failure -> {
                    hapticsManager.reject()
                    // Keep the offer retryable and prompt for a recovery passphrase when an
                    // encrypted restore fails before DB close (wrong typo or mismatched stored key, F-12).
                    if (!result.databaseClosed && encrypted) {
                        _needsPassphrase.value = true
                    } else {
                        _needsPassphrase.value = false
                    }
                    _restartRequired.value = outcome.restartRequired
                    _offer.value = if (outcome.clearOffer) null else _offer.value
                    _resultMessage.value = buildString {
                        append("Restore failed: ${result.message}")
                        append(
                            if (result.databaseClosed) {
                                " Somn must restart before your data loads safely."
                            } else {
                                " Nothing was restored; the backup is kept."
                            }
                        )
                    }
                }
            }
        }
    }

    /** "Not now", dismiss, and Back all defer: the file is kept and the prompt may return. */
    fun decline() {
        val outcome = declineUpdateRestoreOutcome()
        val declinedFile = _offer.value?.file
        if (outcome.deleteOfferFile && PreUpdateBackupFiles.shouldDeleteAfterRestore(false)) {
            declinedFile?.delete()
        }
        if (outcome.markPromptShown) {
            viewModelScope.launch {
                preferencesRepository.updateUpdateRestorePromptShown(true)
            }
        }
        _offer.value = if (outcome.clearOffer) null else _offer.value
        _needsPassphrase.value = false
        _resultMessage.value = null
    }

    fun dismissResult() {
        // RV-H1: when a restart is required the result stays on screen — the only
        // way out is the Restart button, which relaunches the process so Room
        // reopens the restored database and its alarms are re-armed. Dismissing
        // here would strand the app on a closed database with unarmed alarms.
        if (_restartRequired.value) return
        _resultMessage.value = null
    }
}
