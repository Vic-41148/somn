package dev.vic41148.somn.feature.settings

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.vic41148.somn.feature.settings.ui.SettingsCategoryId
import dev.vic41148.somn.feature.settings.ui.SettingsSectionId
import org.junit.Test
import java.io.File

/**
 * CI guard ensuring every Settings section and toggle across both `standalone`
 * and `store` flavors is registered in [SettingsSectionId], placed under its
 * declared [SettingsCategoryId], and discoverable via Settings search.
 */
class SettingsSearchCoverageTest {

    private val repoRoot: File by lazy {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return@lazy dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    private val standaloneFile: File
        get() = File(
            repoRoot,
            "feature/settings/src/standalone/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt"
        )

    private val storeFile: File
        get() = File(
            repoRoot,
            "feature/settings/src/store/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt"
        )

    private val englishStrings: Map<String, String> by lazy {
        val xml = File(repoRoot, "feature/settings/src/main/res/values/strings.xml").readText()
        val regex = Regex("""<string\s+name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        regex.findAll(xml).associate { match ->
            val name = match.groupValues[1]
            val value = match.groupValues[2]
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("\\'", "'")
                .trim()
            name to value
        }
    }

    private data class ScopeEntry(
        val startDepth: Int,
        val kind: String,
        val id: String
    )

    private data class FoundCall(
        val file: String,
        val lineNumber: Int,
        val callName: String,
        val enclosingSection: SettingsSectionId?,
        val enclosingCategory: SettingsCategoryId?,
        val rawTitle: String? = null
    )

    @Test
    fun `every SettingsSectionId has non-empty keywords and phone placement is searchable`() {
        for (section in SettingsSectionId.entries) {
            assertWithMessage("${section.name} must define at least one search keyword")
                .that(section.keywords).isNotEmpty()
            for (keyword in section.keywords) {
                assertWithMessage("${section.name} has a blank keyword")
                    .that(keyword.trim()).isNotEmpty()
                assertWithMessage("${section.name} must match its own keyword '$keyword'")
                    .that(section.matches(keyword)).isTrue()
            }
        }
        assertThat(SettingsSectionId.PHONE_PLACEMENT.category).isEqualTo(SettingsCategoryId.TRACKING)
        listOf("placement", "mattress", "pillow", "on pillow", "under pillow", "nightstand", "матрас", "подушка")
            .forEach { query ->
                assertWithMessage("PHONE_PLACEMENT should match '$query'")
                    .that(SettingsSectionId.PHONE_PLACEMENT.matches(query)).isTrue()
            }
    }

    @Test
    fun `every section call in standalone and store is wrapped in SearchableSection`() {
        val allCalls = scanSettingsScreen(standaloneFile) + scanSettingsScreen(storeFile)
        val sectionCalls = allCalls.filter { it.callName != "SettingToggle" }
        assertThat(sectionCalls).isNotEmpty()

        val unregistered = sectionCalls.filter { it.enclosingSection == null }
        assertWithMessage(
            "Found Settings section(s) not wrapped in SearchableSection(SettingsSectionId.<ID>, ...):\n" +
                unregistered.joinToString("\n") { "  ${it.file}:${it.lineNumber} -> ${it.callName}(" }
        ).that(unregistered).isEmpty()
    }

    @Test
    fun `every SettingsSectionId is rendered in its flavor under its declared category`() {
        val standaloneSections = scanSettingsScreen(standaloneFile).mapNotNull { it.enclosingSection }.toSet()
        val storeSections = scanSettingsScreen(storeFile).mapNotNull { it.enclosingSection }.toSet()

        assertWithMessage("standalone SettingsScreen must render every SettingsSectionId")
            .that(standaloneSections)
            .containsExactlyElementsIn(SettingsSectionId.entries)

        val expectedStore = SettingsSectionId.entries.filterNot { it.standaloneOnly }
        val forbiddenStore = SettingsSectionId.entries.filter { it.standaloneOnly }
        assertWithMessage("store SettingsScreen must render every non-standaloneOnly SettingsSectionId")
            .that(storeSections)
            .containsAtLeastElementsIn(expectedStore)
        assertWithMessage("store SettingsScreen must not render standaloneOnly SettingsSectionId")
            .that(storeSections.intersect(forbiddenStore.toSet()))
            .isEmpty()

        for (file in listOf(standaloneFile, storeFile)) {
            val misplaced = scanSettingsScreen(file).filter { call ->
                val section = call.enclosingSection ?: return@filter false
                call.enclosingCategory != section.category
            }
            assertWithMessage(
                "Found section(s) rendered under a different SettingCategory than declared:\n" +
                    misplaced.joinToString("\n") {
                        "  ${it.file}:${it.lineNumber} -> ${it.enclosingSection} is in ${it.enclosingCategory}, expected ${it.enclosingSection?.category}"
                    }
            ).that(misplaced).isEmpty()
        }
    }

    @Test
    fun `every SettingToggle title is searchable by its enclosing SettingsSectionId`() {
        val toggles = (scanSettingsScreen(standaloneFile) + scanSettingsScreen(storeFile))
            .filter { it.callName == "SettingToggle" }
        assertThat(toggles).isNotEmpty()

        val failures = toggles.mapNotNull { call ->
            val section = call.enclosingSection
                ?: return@mapNotNull "${call.file}:${call.lineNumber} -> SettingToggle is outside SearchableSection"
            val title = call.rawTitle
                ?: return@mapNotNull "${call.file}:${call.lineNumber} -> could not resolve SettingToggle title"
            if (section.matches(title)) null
            else "${call.file}:${call.lineNumber} -> SettingToggle(\"$title\") is not matched by SettingsSectionId.${section.name}"
        }
        assertWithMessage(
            "Found unsearchable SettingToggle title(s):\n" + failures.joinToString("\n") { "  $it" }
        ).that(failures).isEmpty()
    }

    @Test
    fun `shared sections have identical SettingToggle titles in standalone and store`() {
        fun togglesBySection(file: File): Map<SettingsSectionId, Map<String, List<FoundCall>>> =
            scanSettingsScreen(file)
                .filter { it.callName == "SettingToggle" && it.enclosingSection != null && it.rawTitle != null }
                .groupBy { it.enclosingSection!! }
                .mapValues { (_, calls) -> calls.groupBy { it.rawTitle!! } }

        val standalone = togglesBySection(standaloneFile)
        val store = togglesBySection(storeFile)
        val failures = mutableListOf<String>()

        for (section in SettingsSectionId.entries) {
            val standaloneTitles = standalone[section].orEmpty()
            val storeTitles = store[section].orEmpty()
            if (section.standaloneOnly) {
                for ((title, calls) in storeTitles) {
                    for (call in calls) {
                        failures += "${call.file}:${call.lineNumber} -> SettingToggle(\"$title\") is in " +
                            "standaloneOnly section ${section.name} but rendered in store"
                    }
                }
                continue
            }
            for (title in standaloneTitles.keys - storeTitles.keys) {
                val sites = standaloneTitles.getValue(title).joinToString(", ") { "${it.file}:${it.lineNumber}" }
                failures += "section ${section.name}: SettingToggle(\"$title\") at $sites exists in " +
                    "standalone but not in store — shared sections must be flavor-identical"
            }
            for (title in storeTitles.keys - standaloneTitles.keys) {
                val sites = storeTitles.getValue(title).joinToString(", ") { "${it.file}:${it.lineNumber}" }
                failures += "section ${section.name}: SettingToggle(\"$title\") at $sites exists in " +
                    "store but not in standalone — shared sections must be flavor-identical"
            }
        }

        assertWithMessage(
            "Settings toggle flavor drift (shared sections must match exactly; " +
                "standaloneOnly sections are NAS/EXPERIMENTAL/UPDATES):\n" +
                failures.joinToString("\n") { "  $it" }
        ).that(failures).isEmpty()
    }

    private fun scanSettingsScreen(file: File): List<FoundCall> {
        val label = file.relativeTo(repoRoot).path
        val lines = file.readLines()
        val endIndex = lines.indexOfFirst { it.contains("internal fun SettingSection(") }
            .takeIf { it >= 0 } ?: lines.size

        val sectionCallRegex = Regex("""\b(SettingSection|PhonePlacementSection|SmartWakeSensitivitySection|UpdatesSection)\(""")
        val toggleStartRegex = Regex("""\bSettingToggle\(""")
        val searchableRegex = Regex("""\bSearchableSection\(\s*(?:id\s*=\s*)?SettingsSectionId\.([A-Z0-9_]+)""")
        val categoryRegex = Regex("""\bSettingCategory\(""")
        val categoryTitleLiteralRegex = Regex("""title\s*=\s*"([^"]+)"""")
        val stringResRegex = Regex("""stringResource\(\s*(?:[a-zA-Z0-9_.]+\.)?R\.string\.([a-zA-Z0-9_]+)\s*\)""")
        val literalTitleRegex = Regex("""title\s*=\s*"([^"]+)"""")

        val stack = ArrayDeque<ScopeEntry>()
        val results = mutableListOf<FoundCall>()
        var braceDepth = 0
        var pendingScope: Pair<String, String>? = null

        for (i in 0 until endIndex) {
            val rawLine = lines[i]
            val line = stripLineComment(rawLine)
            val lineNo = i + 1

            searchableRegex.find(line)?.let { m ->
                pendingScope = "section" to m.groupValues[1]
            }
            if (categoryRegex.find(line) != null) {
                val window = (i until minOf(i + 4, endIndex)).joinToString(" ") { stripLineComment(lines[it]) }
                val catId = when {
                    window.contains("R.string.profile_category") -> SettingsCategoryId.PROFILE
                    else -> {
                        val lit = categoryTitleLiteralRegex.find(window)?.groupValues?.get(1)
                        when (lit) {
                            "Sleep" -> SettingsCategoryId.SLEEP
                            "Tracking" -> SettingsCategoryId.TRACKING
                            "Alarm" -> SettingsCategoryId.ALARM
                            "Appearance" -> SettingsCategoryId.APPEARANCE
                            "Health" -> SettingsCategoryId.HEALTH
                            "Data" -> SettingsCategoryId.DATA
                            "About" -> SettingsCategoryId.ABOUT
                            else -> null
                        }
                    }
                }
                if (catId != null) {
                    pendingScope = "category" to catId.name
                }
            }

            val enclosingSection = stack.lastOrNull { it.kind == "section" }
                ?.let { runCatching { SettingsSectionId.valueOf(it.id) }.getOrNull() }
            val enclosingCategory = stack.lastOrNull { it.kind == "category" }
                ?.let { runCatching { SettingsCategoryId.valueOf(it.id) }.getOrNull() }

            sectionCallRegex.find(line)?.let { m ->
                results += FoundCall(
                    file = label,
                    lineNumber = lineNo,
                    callName = m.groupValues[1],
                    enclosingSection = enclosingSection,
                    enclosingCategory = enclosingCategory
                )
            }

            if (toggleStartRegex.find(line) != null) {
                val window = (i until minOf(i + 4, endIndex)).joinToString(" ") { stripLineComment(lines[it]) }
                val resolvedTitle = literalTitleRegex.find(window)?.groupValues?.get(1)
                    ?: stringResRegex.find(window)?.groupValues?.get(1)?.let { englishStrings[it] }
                results += FoundCall(
                    file = label,
                    lineNumber = lineNo,
                    callName = "SettingToggle",
                    enclosingSection = enclosingSection,
                    enclosingCategory = enclosingCategory,
                    rawTitle = resolvedTitle
                )
            }

            val sanitized = stripStringLiterals(line)
            for (ch in sanitized) {
                when (ch) {
                    '{' -> {
                        braceDepth++
                        pendingScope?.let { (kind, id) ->
                            stack.addLast(ScopeEntry(braceDepth, kind, id))
                            pendingScope = null
                        }
                    }
                    '}' -> {
                        while (stack.isNotEmpty() && stack.last().startDepth == braceDepth) {
                            stack.removeLast()
                        }
                        braceDepth--
                    }
                }
            }
        }
        return results
    }

    private fun stripLineComment(line: String): String {
        var inString = false
        var escape = false
        for (i in 0 until line.length - 1) {
            val c = line[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && inString) {
                escape = true
                continue
            }
            if (c == '"') inString = !inString
            if (!inString && c == '/' && line[i + 1] == '/') {
                return line.substring(0, i)
            }
        }
        return line
    }

    private fun stripStringLiterals(line: String): String =
        Regex(""""(?:\\.|[^"\\])*"""").replace(line, "\"\"")
}
