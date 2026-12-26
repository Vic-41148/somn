package dev.vic41148.somn.core.data.update

import android.os.Build
import dev.vic41148.somn.core.domain.model.ReleaseInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure org.json parsing of a GitHub/Forgejo releases API response, deliberately defensive: any
 * unknown or missing field maps to a safe default so an API shape tweak cannot crash the checker.
 * Network handling stays in [UpdateRepository], this class is unit-testable with static JSON.
 */
object ReleaseParser {

    /** A recognizable "checksums" line: filename + 64 lowercase hex digits. */
    private val CHECKSUM_LINE =
        Regex("""(?i)^\s*([a-f0-9]{64})\s+(\S+\.apk)\s*$""")

    /** Longest ABIs first so `armeabi-v7a` / `x86_64` match before their prefixes. */
    private val ABI_PATTERNS: List<Pair<String, Regex>> = listOf(
        "arm64-v8a",
        "armeabi-v7a",
        "x86_64",
        "armeabi",
        "x86"
    ).map { abi ->
        abi to Regex("""(?i)(?:^|[-_.])${Regex.escape(abi)}(?:[-.]|\.apk$|$)""")
    }

    /** One release object (the `/releases/latest` shape). */
    fun parseLatest(
        raw: String,
        supportedAbis: List<String> = deviceSupportedAbis()
    ): ReleaseInfo {
        val json = JSONObject(raw)
        return parseRelease(json, supportedAbis)
    }

    /** An array of releases (`/releases` shape), newest-first, drafts filtered by the API already. */
    fun parseHistory(
        raw: String,
        supportedAbis: List<String> = deviceSupportedAbis()
    ): List<ReleaseInfo> {
        val array = JSONArray(raw)
        val out = ArrayList<ReleaseInfo>(array.length())
        for (i in 0 until array.length()) {
            out.add(parseRelease(array.getJSONObject(i), supportedAbis))
        }
        // De-duplicate by tag defensively - a force-pushed tag should not show up twice.
        return out.distinctBy { it.tag }
    }

    internal fun detectAssetAbi(assetName: String): String? =
        ABI_PATTERNS.firstOrNull { (_, regex) -> regex.containsMatchIn(assetName) }?.first

    private fun deviceSupportedAbis(): List<String> =
        runCatching { Build.SUPPORTED_ABIS?.toList().orEmpty() }.getOrDefault(emptyList())

    private fun selectBestApk(
        candidates: List<Pair<String, String>>,
        supportedAbis: List<String>
    ): Pair<String, String>? {
        if (candidates.isEmpty()) return null
        val byAbi = candidates.map { it to detectAssetAbi(it.first) }
        for (abi in supportedAbis) {
            byAbi.firstOrNull { (_, assetAbi) -> assetAbi.equals(abi, ignoreCase = true) }
                ?.let { return it.first }
        }
        // No split matched this device's ABI list (or list is unavailable): fall back to a
        // universal APK so x86 mirrors or future ABIs work without pulling an incompatible split.
        return byAbi.firstOrNull { (_, assetAbi) -> assetAbi == null }?.first
    }

    private fun parseRelease(json: JSONObject, supportedAbis: List<String>): ReleaseInfo {
        val tag = json.optString("tag_name", "").trim()
        val assets = json.optJSONArray("assets") ?: JSONArray()
        val apkCandidates = ArrayList<Pair<String, String>>()
        var checksumAssetUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            when {
                name.endsWith(".apk", ignoreCase = true) &&
                    !name.contains("-store-", ignoreCase = true) &&
                    url.isNotBlank() -> {
                    apkCandidates.add(name to url)
                }
                (name.equals("checksums.txt", ignoreCase = true) ||
                    name.contains("sha256", ignoreCase = true)) && checksumAssetUrl == null -> {
                    checksumAssetUrl = url.ifBlank { null }
                }
            }
        }
        val selectedApk = selectBestApk(apkCandidates, supportedAbis)
        val apkName = selectedApk?.first
        val apkUrl = selectedApk?.second
        val version = versionNameFromTag(tag)

        // Checksum from the body is only a fallback for releases that skip the checksums.txt asset,
        // a matching line naming the specific APK is preferred over the first bare hash.
        val body = json.optString("body", "")
        val checksumFromBody = extractChecksumFromBody(body, apkName)

        return ReleaseInfo(
            tag = tag,
            versionName = version,
            apkUrl = apkUrl,
            checksumSha256 = checksumFromBody,
            checksumAssetUrl = checksumAssetUrl,
            notes = body,
            publishedAt = json.optString("published_at", "").ifBlank { null },
            isPrerelease = json.optBoolean("prerelease", false)
        )
    }

    /** "v0.1.2" -> "0.1.2", anything else is returned as-is (never empty for a real release). */
    fun versionNameFromTag(tag: String): String {
        val trimmed = tag.trim()
        if (trimmed.length > 1 && (trimmed[0] == 'v' || trimmed[0] == 'V')) return trimmed.substring(1)
        return trimmed
    }

    /** Scans a checksums.txt asset body for the line naming [apkName], falls back to the first hash. */
    fun extractChecksumFromBody(body: String, apkName: String?): String? {
        if (body.isBlank()) return null
        for (line in body.lineSequence()) {
            val match = CHECKSUM_LINE.matchEntire(line) ?: continue
            val hash = match.groupValues[1].lowercase()
            if (apkName == null || match.groupValues[2].equals(apkName, ignoreCase = true)) {
                return hash
            }
        }
        // No recognizably named line: refuse. A bare 64-hex string from attacker-writable
        // release notes must never pass the gate on its own.
        return null
    }
}