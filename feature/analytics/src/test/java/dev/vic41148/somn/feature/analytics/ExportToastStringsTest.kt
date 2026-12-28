package dev.vic41148.somn.feature.analytics

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * E1: the CSV and clip export toasts must come from string resources, not
 * hardcoded English literals in [AnalyticsViewModel], so translations can
 * cover them. Source-level guard, following UiLocalizationAndThemeF49Test.
 */
class ExportToastStringsTest {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "feature/analytics/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun exportToastsUseStringResources() {
        val root = repoRoot()
        val strings = File(root, "feature/analytics/src/main/res/values/strings.xml").readText()
        assertThat(strings).contains("<string name=\"csv_saved\">CSV saved</string>")
        assertThat(strings).contains("<string name=\"csv_save_failed\">Could not save CSV</string>")
        assertThat(strings).contains("<string name=\"clip_saved\">Clip saved</string>")
        assertThat(strings).contains("<string name=\"clip_save_failed\">Could not save clip</string>")

        val viewModel = File(
            root,
            "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/AnalyticsViewModel.kt"
        ).readText()
        assertThat(viewModel).contains("R.string.csv_saved")
        assertThat(viewModel).contains("R.string.csv_save_failed")
        assertThat(viewModel).contains("R.string.clip_saved")
        assertThat(viewModel).contains("R.string.clip_save_failed")
        assertThat(viewModel).doesNotContain("\"CSV saved\"")
        assertThat(viewModel).doesNotContain("\"Could not save CSV\"")
        assertThat(viewModel).doesNotContain("\"Clip saved\"")
        assertThat(viewModel).doesNotContain("\"Could not save clip\"")
    }
}
