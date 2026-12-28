package dev.vic41148.somn.core.data.backup

import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * P0-2: a truncated/corrupt key blob must fail with a descriptive
 * [IllegalArgumentException] before any IV/ciphertext slicing, never an
 * [IndexOutOfBoundsException] from `data[0]` or `sliceArray`. The validation runs
 * before the cipher is touched, so these cases need no Android Keystore.
 */
class EncryptionUtilsTest {

    private val utils = EncryptionUtils()

    @Test
    fun `decryptBytes rejects empty input descriptively`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            utils.decryptBytes(ByteArray(0))
        }
        assert(e.message?.contains("empty") == true) { "unexpected message: ${e.message}" }
    }

    @Test
    fun `decryptBytes rejects a zero IV length`() {
        assertThrows(IllegalArgumentException::class.java) {
            utils.decryptBytes(byteArrayOf(0, 1, 2, 3))
        }
    }

    @Test
    fun `decryptBytes rejects an IV length that does not fit the data`() {
        // IV length byte claims 12 bytes but only 2 payload bytes follow (truncated write).
        assertThrows(IllegalArgumentException::class.java) {
            utils.decryptBytes(byteArrayOf(12, 1, 2))
        }
        // IV length equal to the whole array leaves no ciphertext either.
        assertThrows(IllegalArgumentException::class.java) {
            utils.decryptBytes(byteArrayOf(3, 1, 2, 3))
        }
    }
}
