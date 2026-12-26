package dev.vic41148.somn.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the per-ABI size baseline (#91 split APKs): the file must carry the
 * 0.2.5 split measurements, not the stale v0.1.2 universal numbers. When a
 * release legitimately moves sizes, rebuild, re-measure with the documented
 * one-liner, and update both the baseline file and this test.
 */
class AppSizeBaselineTest {

    private fun baselineText(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "APP-SIZE-BASELINE.txt")
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("Could not locate APP-SIZE-BASELINE.txt from ${System.getProperty("user.dir")}")
    }

    @Test
    fun baseline_recordsPerAbiSplitSizesForCurrentRelease() {
        val text = baselineText()

        assertTrue(text.contains("v0.2.5"))
        assertTrue(text.contains("arm64-v8a"))
        assertTrue(text.contains("armeabi-v7a"))
        assertTrue(text.contains("standalone-universal"))
        assertTrue(text.contains("store-universal"))
        assertTrue(text.contains("12,276,797"))
        assertTrue(text.contains("9,514,947"))
        assertTrue(text.contains("17,019,411"))
        assertTrue(text.contains("16,980,011"))
    }

    @Test
    fun baseline_noLongerCarriesStaleV012UniversalNumbers() {
        val text = baselineText()

        assertTrue(!text.contains("v0.1.2"))
        assertTrue(!text.contains("25,001,654"))
    }
}
