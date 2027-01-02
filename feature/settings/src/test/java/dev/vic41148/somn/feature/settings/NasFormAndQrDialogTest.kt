package dev.vic41148.somn.feature.settings

import dev.vic41148.somn.feature.settings.ui.syncNasField
import org.junit.Assert.assertEquals
import org.junit.Test

class NasFormAndQrDialogTest {

    @Test
    fun syncNasField_hydratesNonEmptyDefaultsWhenUntouchedAndPreservesUserDraft() {
        // Cold start starts with placeholder defaults ("443", "/somn") before DataStore emits.
        assertEquals("8443", syncNasField(current = "443", stored = "8443", dirty = false))
        assertEquals("/backups", syncNasField(current = "/somn", stored = "/backups", dirty = false))

        // Once user starts typing (even clearing the field), stored emissions must not overwrite.
        assertEquals("", syncNasField(current = "", stored = "8443", dirty = true))
        assertEquals("/custom", syncNasField(current = "/custom", stored = "/backups", dirty = true))
    }
}
