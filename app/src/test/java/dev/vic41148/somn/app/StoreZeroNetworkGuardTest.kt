package dev.vic41148.somn.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 4.11: static guard ensuring the store flavor strips INTERNET at manifest merge
 * time and removes the NAS sync and YAMNet download UI sections.
 */
class StoreZeroNetworkGuardTest {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir ?: File(".")
    }

    @Test
    fun storeManifestRemovesInternetPermission() {
        val manifest = File(repoRoot(), "app/src/store/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertTrue(manifest.contains("tools:node=\"remove\""))
    }

    @Test
    fun storeSettingsOmitsNetworkSections() {
        val storeSettings = File(
            repoRoot(),
            "feature/settings/src/store/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt"
        ).readText()
        assertFalse(storeSettings.contains("NAS Sync (Self-Hosted)"))
        assertFalse(storeSettings.contains("ML Audio Classification (YAMNet)"))
    }

    @Test
    fun coreDataRetainsInternetForStandalone() {
        val coreManifest = File(repoRoot(), "core/data/src/main/AndroidManifest.xml").readText()
        assertTrue(coreManifest.contains("android.permission.INTERNET"))
    }
}
