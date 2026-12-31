package dev.vic41148.somn.app.updates

import dev.vic41148.somn.core.data.repository.BackupRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-U2/F-U3 wiring contract: declining ("Not now", outside tap, Back) and every
 * failed restore keep the backup file and leave the prompt-shown flag unset, so
 * the offer returns next launch. Only a verified successful restore deletes the
 * file and marks the prompt shown. The ViewModel applies these outcomes directly.
 */
class UpdateRestoreOutcomeTest {

    @Test
    fun declineKeepsFileAndDoesNotMarkShown() {
        val outcome = declineUpdateRestoreOutcome()

        assertFalse(outcome.deleteOfferFile)
        assertFalse(outcome.markPromptShown)
        assertTrue(outcome.clearOffer)
        assertFalse(outcome.restartRequired)
    }

    @Test
    fun failedRestoreBeforeSwapKeepsFileOfferRetryableAndDoesNotMarkShown() {
        val outcome = updateRestoreOutcomeFor(
            BackupRepository.RestoreResult.Failure("boom", databaseClosed = false)
        )

        assertFalse(outcome.deleteOfferFile)
        assertFalse(outcome.markPromptShown)
        assertFalse(outcome.clearOffer)
        assertFalse(outcome.restartRequired)
    }

    @Test
    fun failedRestoreAfterCloseKeepsFileClearsOfferAndRequiresRestart() {
        val outcome = updateRestoreOutcomeFor(
            BackupRepository.RestoreResult.Failure("boom", databaseClosed = true)
        )

        assertFalse(outcome.deleteOfferFile)
        assertFalse(outcome.markPromptShown)
        assertTrue(outcome.clearOffer)
        assertTrue(outcome.restartRequired)
    }

    @Test
    fun needsSafetyCopyDestinationKeepsFileAndDoesNotMarkShown() {
        val outcome = updateRestoreOutcomeFor(
            BackupRepository.RestoreResult.NeedsSafetyCopyDestination
        )

        assertFalse(outcome.deleteOfferFile)
        assertFalse(outcome.markPromptShown)
        assertFalse(outcome.restartRequired)
    }

    @Test
    fun successfulRestoreDeletesFileMarksShownAndRequiresRestart() {
        val outcome = updateRestoreOutcomeFor(
            BackupRepository.RestoreResult.SuccessRestartRequired()
        )

        assertTrue(outcome.deleteOfferFile)
        assertTrue(outcome.markPromptShown)
        assertTrue(outcome.clearOffer)
        assertTrue(outcome.restartRequired)
    }
}
