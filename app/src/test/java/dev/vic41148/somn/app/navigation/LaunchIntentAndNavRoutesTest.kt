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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LaunchIntentAndNavRoutesTest {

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
}
