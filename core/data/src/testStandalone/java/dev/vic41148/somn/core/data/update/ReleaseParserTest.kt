package dev.vic41148.somn.core.data.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseParserTest {

    private fun releaseJson(
        tag: String = "v0.2.0",
        prerelease: Boolean = false,
        apkAsset: Boolean = true,
        checksumAsset: Boolean = false,
        body: String = ""
    ): String {
        val assets = org.json.JSONArray().apply {
            if (apkAsset) {
                put(org.json.JSONObject().apply {
                    put("name", "somn-release.apk")
                    put("browser_download_url", "https://github.com/x/somn/releases/download/$tag/somn-release.apk")
                })
            }
            if (checksumAsset) {
                put(org.json.JSONObject().apply {
                    put("name", "checksums.txt")
                    put("browser_download_url", "https://github.com/x/somn/releases/download/$tag/checksums.txt")
                })
            }
        }
        return org.json.JSONObject().apply {
            put("tag_name", tag)
            put("name", "Somn $tag")
            put("prerelease", prerelease)
            put("published_at", "2026-08-30T12:00:00Z")
            put("body", body)
            put("assets", assets)
        }.toString()
    }

    @Test
    fun `parse latest picks the apk asset and strips the v prefix`() {
        val release = ReleaseParser.parseLatest(releaseJson())
        assertEquals("v0.2.0", release.tag)
        assertEquals("0.2.0", release.versionName)
        assertEquals("https://github.com/x/somn/releases/download/v0.2.0/somn-release.apk", release.apkUrl)
        assertEquals("2026-08-30T12:00:00Z", release.publishedAt)
        assertTrue(!release.isPrerelease)
    }

    @Test
    fun `parse latest marks prereleases`() {
        val release = ReleaseParser.parseLatest(releaseJson(tag = "v0.2.0-rc.1", prerelease = true))
        assertTrue(release.isPrerelease)
        assertEquals("0.2.0-rc.1", release.versionName)
    }

    @Test
    fun `missing assets result in null apk url, not a crash`() {
        val release = ReleaseParser.parseLatest(releaseJson(apkAsset = false))
        assertNull(release.apkUrl)
    }

    @Test
    fun `checksum from named line in checksums body`() {
        val body = """
            abcdef1234567890abcdef1234567890abcdef1234567890abcdef1234567890  somn-release.apk
            ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff  other.apk
        """.trimIndent()
        val sha = ReleaseParser.extractChecksumFromBody(body, "somn-release.apk")
        assertEquals("abcdef1234567890".repeat(4), sha)
    }

    @Test
    fun `checksum refuses bare hash with no apk name`() {
        val body = "release built at 2026-08-30\nhash abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        assertNull(ReleaseParser.extractChecksumFromBody(body, null))
    }

    @Test
    fun `checksum null on blank body`() {
        assertNull(ReleaseParser.extractChecksumFromBody("", "somn-release.apk"))
        assertNull(ReleaseParser.extractChecksumFromBody("no hash in here", "somn-release.apk"))
    }

    @Test
    fun `parse history dedupes by tag`() {
        val raw = "[${releaseJson(tag = "v0.2.0")}, ${releaseJson(tag = "v0.2.0")}, ${releaseJson(tag = "v0.1.2")}]"
        val history = ReleaseParser.parseHistory(raw)
        assertEquals(2, history.size)
        assertEquals(listOf("v0.2.0", "v0.1.2"), history.map { it.tag })
    }

    @Test
    fun `skips apk names containing store and selects standalone apk`() {
        val assets = org.json.JSONArray().apply {
            put(org.json.JSONObject().apply {
                put("name", "Somn-store-v0.2.1.apk")
                put("browser_download_url", "https://github.com/x/somn/releases/download/v0.2.1/Somn-store-v0.2.1.apk")
            })
            put(org.json.JSONObject().apply {
                put("name", "Somn-v0.2.1.apk")
                put("browser_download_url", "https://github.com/x/somn/releases/download/v0.2.1/Somn-v0.2.1.apk")
            })
        }
        val json = org.json.JSONObject().apply {
            put("tag_name", "v0.2.1")
            put("prerelease", false)
            put("body", "")
            put("assets", assets)
        }.toString()
        val release = ReleaseParser.parseLatest(json)
        assertEquals("Somn-v0.2.1.apk", release.apkUrl?.substringAfterLast('/'))
    }

    @Test
    fun `ignores release when only store apk is present`() {
        val assets = org.json.JSONArray().apply {
            put(org.json.JSONObject().apply {
                put("name", "Somn-store-v0.2.1.apk")
                put("browser_download_url", "https://github.com/x/somn/releases/download/v0.2.1/Somn-store-v0.2.1.apk")
            })
        }
        val json = org.json.JSONObject().apply {
            put("tag_name", "v0.2.1")
            put("prerelease", false)
            put("body", "")
            put("assets", assets)
        }.toString()
        val release = ReleaseParser.parseLatest(json)
        assertNull(release.apkUrl)
    }

    @Test
    fun `selects matching arm64 split over universal and matches its sha256 line`() {
        val arm64Hash = "1".repeat(64)
        val armv7Hash = "2".repeat(64)
        val universalHash = "3".repeat(64)
        val body = """
            $arm64Hash  Somn-v0.2.5-arm64-v8a.apk
            $armv7Hash  Somn-v0.2.5-armeabi-v7a.apk
            $universalHash  Somn-v0.2.5.apk
        """.trimIndent()
        val raw = splitReleaseJson(body = body)

        val release = ReleaseParser.parseLatest(raw, supportedAbis = listOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("Somn-v0.2.5-arm64-v8a.apk", release.apkUrl?.substringAfterLast('/'))
        assertEquals(arm64Hash, release.checksumSha256)
    }

    @Test
    fun `selects armeabi-v7a split when device is 32-bit arm`() {
        val release = ReleaseParser.parseLatest(splitReleaseJson(), supportedAbis = listOf("armeabi-v7a", "armeabi"))
        assertEquals("Somn-v0.2.5-armeabi-v7a.apk", release.apkUrl?.substringAfterLast('/'))
    }

    @Test
    fun `falls back to universal apk when device abi has no dedicated split`() {
        val release = ReleaseParser.parseLatest(splitReleaseJson(), supportedAbis = listOf("x86_64", "x86"))
        assertEquals("Somn-v0.2.5.apk", release.apkUrl?.substringAfterLast('/'))
    }

    @Test
    fun `returns null when only incompatible abi splits exist and no universal fallback is attached`() {
        val release = ReleaseParser.parseLatest(
            splitReleaseJson(includeUniversal = false),
            supportedAbis = listOf("x86_64", "x86")
        )
        assertNull(release.apkUrl)
    }

    private fun splitReleaseJson(
        includeUniversal: Boolean = true,
        body: String = ""
    ): String {
        val base = "https://github.com/x/somn/releases/download/v0.2.5"
        val assets = org.json.JSONArray().apply {
            // Deliberately put universal & armv7 BEFORE arm64-v8a to verify ABI preference beats asset order.
            if (includeUniversal) {
                put(org.json.JSONObject().apply {
                    put("name", "Somn-v0.2.5.apk")
                    put("browser_download_url", "$base/Somn-v0.2.5.apk")
                })
            }
            put(org.json.JSONObject().apply {
                put("name", "Somn-v0.2.5-armeabi-v7a.apk")
                put("browser_download_url", "$base/Somn-v0.2.5-armeabi-v7a.apk")
            })
            put(org.json.JSONObject().apply {
                put("name", "Somn-v0.2.5-arm64-v8a.apk")
                put("browser_download_url", "$base/Somn-v0.2.5-arm64-v8a.apk")
            })
            put(org.json.JSONObject().apply {
                put("name", "Somn-store-v0.2.5.apk")
                put("browser_download_url", "$base/Somn-store-v0.2.5.apk")
            })
        }
        return org.json.JSONObject().apply {
            put("tag_name", "v0.2.5")
            put("prerelease", false)
            put("body", body)
            put("assets", assets)
        }.toString()
    }
}