package dev.vic41148.somn.core.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AdaptiveSegmentedSelectorTest {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "core/ui/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun shouldWrapSegmentedLabels_switchesToFlowAtFontScale2OrNarrowWidth() {
        // Normal scale with plenty of segment room uses SingleChoiceSegmentedButtonRow.
        assertFalse(
            shouldWrapSegmentedLabels(
                maxLabelWidthPx = 120f,
                segmentWidthPx = 300f,
                segmentPaddingPx = 72f,
                fontScale = 1.0f
            )
        )
        // Enlarged accessibility font scale (e.g. 2.0) wraps cleanly so "12-hour"/"24-hour" never break mid-word.
        assertTrue(
            shouldWrapSegmentedLabels(
                maxLabelWidthPx = 120f,
                segmentWidthPx = 300f,
                segmentPaddingPx = 72f,
                fontScale = 2.0f
            )
        )
        // Even at 1.0x, overly long translated labels that exceed segment text budget wrap instead of breaking mid-word.
        assertTrue(
            shouldWrapSegmentedLabels(
                maxLabelWidthPx = 250f,
                segmentWidthPx = 280f,
                segmentPaddingPx = 72f,
                fontScale = 1.0f
            )
        )
    }

    @Test
    fun allSegmentedButtonRowsAcrossFeaturesUseAdaptiveSegmentedSelector() {
        val root = repoRoot()
        val filesToCheck = listOf(
            "feature/onboarding/src/main/java/dev/vic41148/somn/feature/onboarding/ui/LanguageScreen.kt",
            "feature/settings/src/standalone/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt",
            "feature/settings/src/store/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt",
            "feature/settings/src/standalone/java/dev/vic41148/somn/feature/settings/updates/UpdatesSection.kt"
        )
        for (rel in filesToCheck) {
            val content = File(root, rel).readText()
            assertFalse("$rel still has bare SingleChoiceSegmentedButtonRow", content.contains("SingleChoiceSegmentedButtonRow("))
            assertTrue("$rel should use AdaptiveSegmentedSelector", content.contains("AdaptiveSegmentedSelector("))
        }
    }
}
