package dev.vic41148.somn.core.data.database

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * P0-2: the database key file is written via temp-file + fsync + rename, so a kill
 * mid-write can never leave a truncated key behind, and a second write replaces the
 * first complete file rather than truncating it in place.
 */
class AtomicKeyFileWriteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `atomic write creates the target with the exact bytes and no temp leftover`() {
        val target = tmp.newFile("db_key.bin")
        target.delete() // writeFileAtomically creates via rename; start absent like first use.

        writeFileAtomically(target, byteArrayOf(1, 2, 3, 4))

        assertArrayEquals(byteArrayOf(1, 2, 3, 4), target.readBytes())
        assertFalse(
            "temp file must not survive a successful write",
            java.io.File(tmp.root, "db_key.bin.tmp").exists()
        )
    }

    @Test
    fun `atomic rewrite replaces the previous content completely`() {
        val target = tmp.newFile("db_key.bin")
        writeFileAtomically(target, byteArrayOf(9, 9, 9, 9, 9))

        writeFileAtomically(target, byteArrayOf(7, 7))

        // Shorter second write: no trailing bytes from the first may survive.
        assertArrayEquals(byteArrayOf(7, 7), target.readBytes())
        assertEquals(2L, target.length())
        assertFalse(java.io.File(tmp.root, "db_key.bin.tmp").exists())
    }
}
