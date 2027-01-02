package dev.vic41148.somn.core.ui.theme

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Guard for the shared top-anchored expand/collapse motion: raw
 * expandVertically()/shrinkVertically() calls outside Motion.kt reintroduce
 * the bottom-anchor clipping bug in scrollable lists (see Motion.kt docs).
 */
class SomnMotionGuardTest {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    private val rawTransition = Regex("""\b(expandVertically|shrinkVertically)\s*\(""")

    @Test
    fun noRawExpandShrinkOutsideMotionFile() {
        val root = repoRoot()
        val motionPath = "core/ui/src/main/java/dev/vic41148/somn/core/ui/theme/Motion.kt"
        val offenders = mutableListOf<String>()
        for (top in listOf("app", "core", "feature")) {
            root.resolve(top).walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val rel = file.relativeTo(root).path.replace('\\', '/')
                    if (rel == motionPath) return@forEach
                    if (!rel.contains("/src/main/") && !rel.contains("/src/standalone/") && !rel.contains("/src/store/")) {
                        return@forEach
                    }
                    val text = file.readText()
                    for (match in rawTransition.findAll(text)) {
                        val line = text.take(match.range.first).count { it == '\n' } + 1
                        offenders += "$rel:$line -> ${match.value.trim()}"
                    }
                }
        }
        if (offenders.isNotEmpty()) {
            fail(
                "Raw expandVertically()/shrinkVertically() outside Motion.kt defaults to " +
                    "bottom-anchored transitions that clip in scrollable lists — use " +
                    "SomnMotion.expandTop()/collapseTop():\n" + offenders.joinToString("\n") { "  $it" }
            )
        }
    }

    @Test
    fun somnMotionDurationsArePositiveAndFadeNotLongerThanCollapse() {
        assertTrue("EXPAND_DURATION_MS must be > 0", SomnMotion.EXPAND_DURATION_MS > 0)
        assertTrue("COLLAPSE_DURATION_MS must be > 0", SomnMotion.COLLAPSE_DURATION_MS > 0)
        assertTrue(
            "FADE_DURATION_MS (${SomnMotion.FADE_DURATION_MS}) must be <= COLLAPSE_DURATION_MS " +
                "(${SomnMotion.COLLAPSE_DURATION_MS}) so content never fades into a blank void",
            SomnMotion.FADE_DURATION_MS <= SomnMotion.COLLAPSE_DURATION_MS
        )
    }

    @Test
    fun expandAndCollapseTopConstructCleanly() {
        assertNotNull(SomnMotion.expandTop())
        assertNotNull(SomnMotion.collapseTop())
    }
}
