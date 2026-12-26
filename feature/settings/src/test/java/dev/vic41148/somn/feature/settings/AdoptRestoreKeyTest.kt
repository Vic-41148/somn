package dev.vic41148.somn.feature.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-R4: the adopt-key offer after an encrypted restore appears only when the user
 * proved they hold a key this install does not already store. Offering it when the
 * key is already stored (or no key was used) would prompt on every restore for nothing.
 */
class AdoptRestoreKeyTest {

    @Test
    fun `offers adoption when the restore key differs from the stored key`() {
        assertTrue(
            shouldOfferAdoptedRestoreKey(
                usedPassphrase = true,
                entered = "OLD-KEY",
                stored = null
            )
        )
        assertTrue(
            shouldOfferAdoptedRestoreKey(
                usedPassphrase = true,
                entered = "OLD-KEY",
                stored = "OTHER-KEY"
            )
        )
    }

    @Test
    fun `does not offer adoption when the entered key is already stored`() {
        assertFalse(
            shouldOfferAdoptedRestoreKey(
                usedPassphrase = true,
                entered = "SAME-KEY",
                stored = "SAME-KEY"
            )
        )
    }

    @Test
    fun `does not offer adoption without a used passphrase`() {
        assertFalse(
            shouldOfferAdoptedRestoreKey(
                usedPassphrase = false,
                entered = null,
                stored = null
            )
        )
        assertFalse(
            shouldOfferAdoptedRestoreKey(
                usedPassphrase = true,
                entered = "  ",
                stored = null
            )
        )
    }
}
