package dev.vic41148.somn.core.data.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetRefresherTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WidgetRefresher.init(context)
    }

    @Test
    fun notifyAll_dispatchesExplicitComponentAppWidgetUpdatesForBoundWidgetsOnly() {
        val manager = AppWidgetManager.getInstance(context)
        val shadowManager = shadowOf(manager)

        val boundProvider = ComponentName(context.packageName, "dev.vic41148.somn.app.widget.AlarmGlanceWidget")
        val emptyProvider = ComponentName(context.packageName, "dev.vic41148.somn.app.widget.SleepDebtWidget")
        val thirdPartyProvider = ComponentName("com.other.app", "com.other.app.OtherWidget")

        val boundInfo = AppWidgetProviderInfo().apply { provider = boundProvider }
        shadowManager.addInstalledProvider(boundInfo)
        shadowManager.addInstalledProvider(AppWidgetProviderInfo().apply { provider = emptyProvider })
        shadowManager.addInstalledProvider(AppWidgetProviderInfo().apply { provider = thirdPartyProvider })
        shadowManager.addBoundWidget(101, boundInfo)
        shadowManager.addBoundWidget(102, boundInfo)

        WidgetRefresher.notifyAll()

        val broadcasts = shadowOf(context as android.app.Application).broadcastIntents
        assertEquals(1, broadcasts.size)
        val sent = broadcasts.single()
        assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, sent.action)
        assertEquals(boundProvider, sent.component)
        assertArrayEquals(intArrayOf(101, 102), sent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS))
    }

    @Test
    fun notifyAction_dispatchesExplicitComponentBroadcastsForTrackingStateChanges() {
        val manager = AppWidgetManager.getInstance(context)
        val shadowManager = shadowOf(manager)

        val toggleProvider = ComponentName(context.packageName, "dev.vic41148.somn.app.widget.TrackingToggleWidget")
        val briefingProvider = ComponentName(context.packageName, "dev.vic41148.somn.app.widget.MorningBriefingWidget")
        val toggleInfo = AppWidgetProviderInfo().apply { provider = toggleProvider }
        val briefingInfo = AppWidgetProviderInfo().apply { provider = briefingProvider }
        shadowManager.addInstalledProvider(toggleInfo)
        shadowManager.addInstalledProvider(briefingInfo)
        shadowManager.addBoundWidget(7, toggleInfo)
        shadowManager.addBoundWidget(8, briefingInfo)

        WidgetRefresher.notifyAction(context, "dev.vic41148.somn.action.TRACKING_STATE_CHANGED")

        val broadcasts = shadowOf(context as android.app.Application).broadcastIntents
        val components = broadcasts.map { it.component }.toSet()
        assertTrue(broadcasts.all { it.action == "dev.vic41148.somn.action.TRACKING_STATE_CHANGED" })
        assertEquals(setOf(toggleProvider, briefingProvider), components)
    }

    @Test
    fun notifyAction_fallsBackToPackageBroadcastWhenNoProvidersAreRegistered() {
        WidgetRefresher.notifyAction(context, "dev.vic41148.somn.action.TRACKING_STATE_CHANGED")

        val sent: Intent = shadowOf(context as android.app.Application).broadcastIntents.single()
        assertEquals("dev.vic41148.somn.action.TRACKING_STATE_CHANGED", sent.action)
        assertEquals(context.packageName, sent.`package`)
    }
}
