package dev.vic41148.somn.feature.alarm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AlarmManifestTest {

    private val manifest: String = listOf(
        File("src/main/AndroidManifest.xml"),
        File("feature/alarm/src/main/AndroidManifest.xml")
    ).first { it.exists() }.readText()

    @Test
    fun `firing activity is not exported`() {
        val activityTag = Regex(
            """<activity[^>]*AlarmActivity[^>]*>""", RegexOption.DOT_MATCHES_ALL
        ).find(manifest)?.value ?: error("AlarmActivity tag not found")
        assertTrue(
            "AlarmActivity must not be exported to other apps",
            activityTag.contains("android:exported=\"false\"")
        )
    }

    @Test
    fun `boot receiver reschedules alarms on clock and timezone changes`() {
        val receiverTag = Regex(
            """<receiver[^>]*BootReceiver[^>]*>.*?</receiver>""", RegexOption.DOT_MATCHES_ALL
        ).find(manifest)?.value ?: error("BootReceiver tag not found")
        listOf("LOCKED_BOOT_COMPLETED", "BOOT_COMPLETED", "TIME_SET", "TIMEZONE_CHANGED", "MY_PACKAGE_REPLACED")
            .forEach { action ->
                assertTrue(
                    "BootReceiver must handle $action",
                    receiverTag.contains(action)
                )
            }
        assertTrue("BootReceiver must be directBootAware", receiverTag.contains("android:directBootAware=\"true\""))
    }
}
