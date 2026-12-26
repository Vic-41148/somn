package dev.vic41148.somn.feature.settings

import dev.vic41148.somn.feature.settings.ui.syncNasField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NasFormAndQrDialogTest {

    private fun settingsRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "feature/settings/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun syncNasField_hydratesNonEmptyDefaultsWhenUntouchedAndPreservesUserDraft() {
        // Cold start starts with placeholder defaults ("443", "/somn") before DataStore emits.
        assertEquals("8443", syncNasField(current = "443", stored = "8443", dirty = false))
        assertEquals("/backups", syncNasField(current = "/somn", stored = "/backups", dirty = false))

        // Once user starts typing (even clearing the field), stored emissions must not overwrite.
        assertEquals("", syncNasField(current = "", stored = "8443", dirty = true))
        assertEquals("/custom", syncNasField(current = "/custom", stored = "/backups", dirty = true))
    }

    @Test
    fun bothFlavorsUseHydrationHelperAndSharedQrDialogCleansUpCameraAndExecutor() {
        val root = settingsRoot()
        val standaloneScreen = File(
            root,
            "feature/settings/src/standalone/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt"
        ).readText()
        assertTrue("standalone SettingsScreen must hydrate nasPortInput", standaloneScreen.contains("LaunchedEffect(settings.nasPort)"))
        assertTrue("standalone SettingsScreen must hydrate nasPathInput via syncNasField", standaloneScreen.contains("syncNasField(nasPathInput, settings.nasPath, nasPathDirty)"))
        assertEquals("standalone SettingsScreen should not duplicate QRSetupDialog", false, standaloneScreen.contains("fun QRSetupDialog("))

        // 4.11: store flavor is strictly offline and omits the NAS form entirely.
        val storeScreen = File(
            root,
            "feature/settings/src/store/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt"
        ).readText()
        assertEquals("store SettingsScreen should omit NAS form", false, storeScreen.contains("nasPortInput"))
        assertEquals("store SettingsScreen should not duplicate QRSetupDialog", false, storeScreen.contains("fun QRSetupDialog("))

        val qrDialog = File(
            root,
            "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/QRSetupDialog.kt"
        ).readText()
        assertTrue(qrDialog.contains("DisposableEffect(Unit)"))
        assertTrue(qrDialog.contains("unbindAll()"))
        assertTrue(qrDialog.contains("executor.shutdown()"))
        assertTrue(qrDialog.contains("mainExecutor.execute"))
        assertTrue(qrDialog.contains("scanHandled"))
    }
}
