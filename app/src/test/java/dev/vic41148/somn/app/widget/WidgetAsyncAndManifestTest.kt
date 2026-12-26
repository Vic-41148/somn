package dev.vic41148.somn.app.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.feature.tracking.service.SleepTrackingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WidgetAsyncAndManifestTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        WidgetAsync.dispatcher = Dispatchers.IO
        WidgetAsync.scopeFactory = { CoroutineScope(WidgetAsync.dispatcher + SupervisorJob()) }
        WidgetAsync.goAsyncFinisher = { provider ->
            val pending = runCatching { provider.goAsync() }.getOrNull()
            pending?.let { { it.finish() } }
        }
    }

    private fun appRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "app/src/main/AndroidManifest.xml").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun morningBriefingWidget_handlesTrackingStateChangedAndAcquiresOnePendingResultForBatch() {
        val manager = AppWidgetManager.getInstance(context)
        val providerName = ComponentName(context, MorningBriefingWidget::class.java)
        val info = AppWidgetProviderInfo().apply { provider = providerName }
        shadowOf(manager).addBoundWidget(21, info)
        shadowOf(manager).addBoundWidget(22, info)

        val acquireCount = AtomicInteger(0)
        val finishLatch = CountDownLatch(1)
        WidgetAsync.goAsyncFinisher = {
            acquireCount.incrementAndGet()
            ({ finishLatch.countDown() })
        }

        val widget = MorningBriefingWidget()
        widget.onReceive(context, Intent(SleepTrackingService.ACTION_TRACKING_STATE_CHANGED))

        assertTrue("goAsync finisher did not complete", finishLatch.await(5, TimeUnit.SECONDS))
        assertEquals("goAsync must be called exactly once for the widget ID batch", 1, acquireCount.get())
    }

    @Test
    fun widgetAsync_finishesPendingResultEvenWhenEmptyOrThrowing() {
        val acquireCount = AtomicInteger(0)
        val finished = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        WidgetAsync.goAsyncFinisher = {
            acquireCount.incrementAndGet()
            ({
                finished.set(true)
                latch.countDown()
            })
        }

        val widget = DailyStatsWidget()
        WidgetAsync.launch(widget, intArrayOf()) { }
        assertEquals(0, acquireCount.get())

        val rendered = AtomicInteger(0)
        WidgetAsync.launch(widget, intArrayOf(1, 2)) { id ->
            rendered.incrementAndGet()
            if (id == 1) error("boom")
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(1, acquireCount.get())
        assertTrue(finished.get())
    }

    @Test
    fun exactAlarmPermissions_declaredOnceInAlarmFeatureWithScheduleCappedAtSdk32() {
        val root = appRoot()
        val appManifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        val alarmManifest = File(root, "feature/alarm/src/main/AndroidManifest.xml").readText()
        val combined = appManifest + alarmManifest

        assertTrue(
            "SCHEDULE_EXACT_ALARM must carry maxSdkVersion 32 (API 31-32 fallback only)",
            alarmManifest.contains(
                "<uses-permission android:name=\"android.permission.SCHEDULE_EXACT_ALARM\" android:maxSdkVersion=\"32\" />"
            )
        )
        assertTrue(
            "USE_EXACT_ALARM must stay declared for API 33+ alarm-clock apps",
            alarmManifest.contains("<uses-permission android:name=\"android.permission.USE_EXACT_ALARM\" />")
        )
        assertEquals(
            "SCHEDULE_EXACT_ALARM must be declared exactly once across both manifests",
            1, combined.split("android.permission.SCHEDULE_EXACT_ALARM").size - 1
        )
        assertEquals(
            "USE_EXACT_ALARM must be declared exactly once across both manifests",
            1, combined.split("android.permission.USE_EXACT_ALARM").size - 1
        )
        assertTrue(
            "app manifest must not keep a redundant copy of either exact-alarm permission",
            !appManifest.contains("SCHEDULE_EXACT_ALARM") && !appManifest.contains("USE_EXACT_ALARM")
        )
    }

    @Test
    fun allDbWidgetsUseSharedWidgetAsyncHelperAndManifestRegistersMorningBriefingTrackingAction() {
        val root = appRoot()
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        val morningBlock = manifest.substringAfter("MorningBriefingWidget").substringBefore("</receiver>")
        assertTrue(
            "MorningBriefingWidget must register TRACKING_STATE_CHANGED in AndroidManifest.xml",
            morningBlock.contains("dev.vic41148.somn.action.TRACKING_STATE_CHANGED")
        )

        val dbWidgets = listOf(
            "AlarmGlanceWidget.kt",
            "DailyStatsWidget.kt",
            "MorningBriefingWidget.kt",
            "RhythmWidget.kt",
            "SleepDebtWidget.kt",
            "WeeklyStatsWidget.kt"
        )
        for (name in dbWidgets) {
            val src = File(root, "app/src/main/java/dev/vic41148/somn/app/widget/$name").readText()
            assertTrue("$name must use WidgetAsync.launch (goAsync)", src.contains("WidgetAsync.launch("))
            assertEquals("$name must not keep bare widgetScope", false, src.contains("widgetScope"))
        }
    }
}
