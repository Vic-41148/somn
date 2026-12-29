package dev.vic41148.somn.core.data.update

import dev.vic41148.somn.core.data.util.Checksum
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChecksumTest {

    private val tempFiles = mutableListOf<File>()

    private fun tempFile(contents: String): File =
        File.createTempFile("checksum", ".bin").apply {
            writeBytes(contents.toByteArray())
            tempFiles += this
        }

    @After
    fun tearDown() {
        tempFiles.forEach { it.delete() }
        tempFiles.clear()
    }

    @Test
    fun `sha256 of a file matches the streaming variant`() {
        val file = tempFile("somn checksum test")
        assertEquals(Checksum.sha256("somn checksum test".toByteArray()), Checksum.sha256(file))
        assertEquals(64, Checksum.sha256(file).length)
    }

    @Test
    fun `matching and uppercase checksums pass`() {
        val file = tempFile("hello")
        val hex = Checksum.sha256(file)
        assertTrue(Checksum.sha256Matches(hex, hex))
        assertTrue(Checksum.sha256Matches(hex.uppercase(), hex))
        assertFalse(Checksum.sha256Matches("", hex))
    }

    @Test
    fun `verifyChecksum rejects a tampered apk and deletes it`() {
        val file = tempFile("hello")
        val wrong = "0000000000000000000000000000000000000000000000000000000000000000"
        assertThrows(ChecksumMismatchException::class.java) {
            UpdateRepository.verifyChecksum(file, wrong)
        }
        assertFalse(file.exists())
    }

    @Test
    fun `verifyChecksum refuses a release with no published checksum`() {
        val file = tempFile("hello")
        assertThrows(ChecksumMismatchException::class.java) {
            UpdateRepository.verifyChecksum(file, null)
        }
        assertFalse(file.exists())
    }

    @Test
    fun `verifyChecksum accepts a correct checksum`() {
        val file = tempFile("hello")
        UpdateRepository.verifyChecksum(file, Checksum.sha256(file))
        assertTrue(file.exists())
    }

    @Test
    fun `stable checksum resolution falls back to the parsed checksum when the fetch fails`() {
        // P1-7: checksums.txt fetch returned nothing (404/network) — the digest the
        // parser extracted from the release must be preserved, not discarded.
        val parsed = "aabbccddeeff00112233445566778899".repeat(2)

        assertEquals(parsed, UpdateRepository.resolveStableChecksum(fetchedChecksum = null, parsedChecksum = parsed))
        assertEquals(parsed, UpdateRepository.resolveStableChecksum(fetchedChecksum = "  ", parsedChecksum = parsed))
        // Fetched value still wins when present; both absent stays null (install refuses).
        assertEquals("fetched", UpdateRepository.resolveStableChecksum(fetchedChecksum = "fetched", parsedChecksum = parsed))
        assertEquals(null, UpdateRepository.resolveStableChecksum(fetchedChecksum = null, parsedChecksum = null))
        assertEquals(null, UpdateRepository.resolveStableChecksum(fetchedChecksum = "", parsedChecksum = ""))
    }

    @Test
    fun `isAllowedHost accepts allowed github hosts and rejects others`() {
        assertTrue(UpdateRepository.isAllowedHost("https://api.github.com/repos/x/y/releases"))
        assertTrue(UpdateRepository.isAllowedHost("https://github.com/x/y/releases/download/v1/app.apk"))
        assertTrue(UpdateRepository.isAllowedHost("https://objects.githubusercontent.com/blob123"))
        assertTrue(UpdateRepository.isAllowedHost("https://release-assets.githubusercontent.com/asset456"))
        assertTrue(UpdateRepository.isAllowedHost("https://github-releases.githubusercontent.com/asset789"))
        assertFalse(UpdateRepository.isAllowedHost("https://raw.githubusercontent.com/user/repo/main/app.apk"))
        assertFalse(UpdateRepository.isAllowedHost("https://gist.github.com/user/12345/raw/app.apk"))
        assertFalse(UpdateRepository.isAllowedHost("http://github.com/not-https"))
        assertFalse(UpdateRepository.isAllowedHost("https://malicious.com/app.apk"))
    }
}
