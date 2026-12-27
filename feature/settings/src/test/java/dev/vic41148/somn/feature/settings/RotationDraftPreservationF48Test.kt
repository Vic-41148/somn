package dev.vic41148.somn.feature.settings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RotationDraftPreservationF48Test {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "feature/settings/src/main").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun editAndFormScreensPreserveDraftStateWithRememberSaveable() {
        val root = repoRoot()

        val alarmEdit = File(root, "feature/alarm/src/main/java/dev/vic41148/somn/feature/alarm/ui/AlarmEditScreen.kt").readText()
        assertTrue(alarmEdit.contains("var repeatDays by rememberSaveable"))
        assertTrue(alarmEdit.contains("var isInitialized by rememberSaveable"))
        assertTrue(alarmEdit.contains("var hour by rememberSaveable(alarmId)"))
        assertTrue(alarmEdit.contains("var minute by rememberSaveable(alarmId)"))

        val dailyLog = File(root, "feature/habits/src/main/java/dev/vic41148/somn/feature/habits/ui/DailyLogScreen.kt").readText()
        assertTrue(dailyLog.contains("var expanded by rememberSaveable"))

        val meno = File(root, "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/MenopauseSurveyScreen.kt").readText()
        assertTrue(meno.contains("var answers by rememberSaveable"))
        assertTrue(meno.contains("var answersDirty by rememberSaveable"))

        val backup = File(root, "feature/settings/src/main/java/dev/vic41148/somn/feature/settings/ui/DataExportBackupScreen.kt").readText()
        assertTrue(backup.contains("var existingKeyInput by rememberSaveable"))
        assertTrue(backup.contains("var pendingRestoreUriString by rememberSaveable"))
        assertTrue(backup.contains("var passphrase by rememberSaveable(uriStr)"))
    }
}
