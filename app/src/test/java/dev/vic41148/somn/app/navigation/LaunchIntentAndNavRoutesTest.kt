package dev.vic41148.somn.app.navigation

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.app.widget.widgetMainLaunchPendingIntent
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LaunchIntentAndNavRoutesTest {

    private fun appRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "app/src/main/java").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun widgetMainLaunchPendingIntent_includesSingleTopClearTopAndExtras() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val pending = widgetMainLaunchPendingIntent(context, 42) {
            putExtra(SleepTrackingService.EXTRA_OPEN_TRACKING, true)
        }
        val savedIntent = shadowOf(pending).savedIntent
        val expectedFlags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(expectedFlags, savedIntent.flags and expectedFlags)
        assertTrue(savedIntent.getBooleanExtra(SleepTrackingService.EXTRA_OPEN_TRACKING, false))
    }

    @Test
    fun allWidgetsUseSharedLaunchHelper_mainActivityUpdatesLatestIntent_andNavGraphHidesDetailRoutes() {
        val root = appRoot()
        val widgets = listOf(
            "AlarmGlanceWidget.kt",
            "DailyStatsWidget.kt",
            "MorningBriefingWidget.kt",
            "RhythmWidget.kt",
            "SleepDebtWidget.kt",
            "TrackingToggleWidget.kt",
            "WeeklyStatsWidget.kt"
        )
        for (name in widgets) {
            val src = File(root, "app/src/main/java/dev/vic41148/somn/app/widget/$name").readText()
            assertTrue("$name must use widgetMainLaunchPendingIntent", src.contains("widgetMainLaunchPendingIntent("))
        }

        val mainActivity = File(root, "app/src/main/java/dev/vic41148/somn/app/MainActivity.kt").readText()
        assertTrue(mainActivity.contains("latestIntent by mutableStateOf"))
        assertTrue(mainActivity.contains("launchIntent = latestIntent"))

        val navGraph = File(root, "app/src/main/java/dev/vic41148/somn/app/navigation/SleepNavGraph.kt").readText()
        val hideBlock = navGraph.substringAfter("private val hideNavRoutes").substringBefore(")")
        assertTrue(hideBlock.contains("\"session_detail/{sessionId}\""))
        assertTrue(hideBlock.contains("\"licenses\""))
        assertTrue(hideBlock.contains("\"updates\""))
        assertTrue(navGraph.contains("activeIntent.removeExtra(SleepTrackingService.EXTRA_OPEN_TRACKING)"))
    }

    @Test
    fun allTabScreensReserveFloatingDockClearance() {
        val root = appRoot()
        val tabScreens = listOf(
            "feature/tracking/src/main/java/dev/vic41148/somn/feature/tracking/ui/HomeScreen.kt" to "height(96.dp)",
            "feature/habits/src/main/java/dev/vic41148/somn/feature/habits/ui/DailyLogScreen.kt" to "height(96.dp)",
            "feature/analytics/src/main/java/dev/vic41148/somn/feature/analytics/ui/HistoryScreen.kt" to "height(96.dp)",
            "feature/alarm/src/main/java/dev/vic41148/somn/feature/alarm/ui/AlarmListScreen.kt" to "height(96.dp)",
            "feature/settings/src/standalone/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt" to "bottom = 96.dp",
            "feature/settings/src/store/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt" to "bottom = 96.dp"
        )
        for ((rel, token) in tabScreens) {
            val src = File(root, rel).readText()
            assertTrue("$rel must clear floating dock ($token)", src.contains(token))
        }
    }
}
