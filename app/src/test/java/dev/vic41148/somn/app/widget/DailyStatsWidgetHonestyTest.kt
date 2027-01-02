package dev.vic41148.somn.app.widget

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DailyStatsWidgetHonestyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun sessionEntity(
        efficiency: Float,
        deep: Float,
        light: Float,
        rem: Float
    ) = SleepSessionEntity(
        id = 1L,
        startTimeMillis = 1_767_841_200_000L,
        endTimeMillis = 1_767_866_400_000L,
        sleepDurationMinutes = 420,
        timeInBedMinutes = 420,
        sleepEfficiency = efficiency,
        deepSleepPercent = deep,
        lightSleepPercent = light,
        remSleepPercent = rem,
        sleepScore = 80,
        isCompleted = true
    )

    @Test
    fun flatTrackedNight_hidesStageBarAndLegend_drawsNoAwakeBar_showsDashForEfficiency() {
        val state = buildDailyWidgetState(
            session = sessionEntity(efficiency = 100f, deep = 0f, light = 0f, rem = 0f),
            hasEpochs = true,
            showScores = true
        ) as DailyWidgetState.Content
        assertFalse(state.stagesEstimated)
        assertFalse(state.efficiencyEstimated)

        val views = RemoteViews(context.packageName, R.layout.widget_daily_stats)
        applyDailyWidgetState(context, context, views, state)
        val root = views.apply(context, FrameLayout(context))

        val stageBar = root.findViewById<ImageView>(R.id.widget_daily_stages)
        val legend = root.findViewById<TextView>(R.id.widget_daily_legend)
        val duration = root.findViewById<TextView>(R.id.widget_daily_duration)

        assertEquals(View.GONE, stageBar.visibility)
        assertEquals(View.GONE, legend.visibility)
        assertEquals("", legend.text.toString())
        assertTrue(duration.text.toString().contains("—"))
        assertFalse(duration.text.toString().contains("100%"))

        // Verify empty stage bar bitmap has zero non-transparent (no awake) pixels.
        val emptyBar = WidgetCharts.drawStageBar(context, 0f, 0f, 0f, 0f)
        var nonTransparent = 0
        for (y in 0 until emptyBar.height) {
            for (x in 0 until emptyBar.width) {
                if (Color.alpha(emptyBar.getPixel(x, y)) != 0) nonTransparent++
            }
        }
        assertEquals(0, nonTransparent)
    }

    @Test
    fun manualNoEpochNight_keepsEfficiency_hidesStages() {
        val state = buildDailyWidgetState(
            session = sessionEntity(efficiency = 90f, deep = 0f, light = 0f, rem = 0f),
            hasEpochs = false,
            showScores = true
        ) as DailyWidgetState.Content
        assertFalse(state.stagesEstimated)
        assertTrue(state.efficiencyEstimated)

        val views = RemoteViews(context.packageName, R.layout.widget_daily_stats)
        applyDailyWidgetState(context, context, views, state)
        val root = views.apply(context, FrameLayout(context))

        assertEquals(View.GONE, root.findViewById<ImageView>(R.id.widget_daily_stages).visibility)
        assertEquals(View.GONE, root.findViewById<TextView>(R.id.widget_daily_legend).visibility)
        assertTrue(root.findViewById<TextView>(R.id.widget_daily_duration).text.toString().contains("90%"))
    }

    @Test
    fun normalEstimatedNight_showsStageBarLegendAndEfficiency() {
        val state = buildDailyWidgetState(
            session = sessionEntity(efficiency = 92f, deep = 20f, light = 55f, rem = 20f),
            hasEpochs = true,
            showScores = true
        ) as DailyWidgetState.Content
        assertTrue(state.stagesEstimated)
        assertTrue(state.efficiencyEstimated)

        val views = RemoteViews(context.packageName, R.layout.widget_daily_stats)
        applyDailyWidgetState(context, context, views, state)
        val root = views.apply(context, FrameLayout(context))

        assertEquals(View.VISIBLE, root.findViewById<ImageView>(R.id.widget_daily_stages).visibility)
        assertEquals(View.VISIBLE, root.findViewById<TextView>(R.id.widget_daily_legend).visibility)
        assertEquals("Deep 20% · REM 20%", root.findViewById<TextView>(R.id.widget_daily_legend).text.toString())
        assertTrue(root.findViewById<TextView>(R.id.widget_daily_duration).text.toString().contains("92%"))
    }

    @Test
    fun showScoresFalse_hidesRingContainerAndDrawsNoRedArcDot() {
        val state = buildDailyWidgetState(
            session = sessionEntity(efficiency = 92f, deep = 20f, light = 55f, rem = 20f),
            hasEpochs = true,
            showScores = false
        ) as DailyWidgetState.Content
        val views = RemoteViews(context.packageName, R.layout.widget_daily_stats)
        applyDailyWidgetState(context, context, views, state)
        val root = views.apply(context, FrameLayout(context))

        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_daily_ring_container).visibility)
        assertEquals(View.GONE, root.findViewById<ImageView>(R.id.widget_daily_ring).visibility)
        assertEquals(View.GONE, root.findViewById<TextView>(R.id.widget_daily_score).visibility)

        val emptyRing = WidgetRings.drawScoreRing(context, 0, night = false)
        val redArcColor = 0xFFEF5350.toInt()
        var redPixels = 0
        for (y in 0 until emptyRing.height) {
            for (x in 0 until emptyRing.width) {
                if (emptyRing.getPixel(x, y) == redArcColor) redPixels++
            }
        }
        assertEquals(0, redPixels)
    }

    @Test
    fun preV027FlatAllLightEpochs_hidesStagesAndEfficiencyAndCapsDuration() {
        val start = 1_767_841_200_000L
        val flatLightEpochs = (0 until 12).map { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = start + i * 30_000L,
                stage = SleepStage.LIGHT,
                movementMagnitude = 0.0005f,
                movementVariability = 0.0002f
            )
        }
        val state = buildDailyWidgetState(
            session = sessionEntity(efficiency = 100f, deep = 0f, light = 100f, rem = 0f).copy(
                startTimeMillis = start,
                endTimeMillis = start + 12 * 30_000L,
                sleepDurationMinutes = 40,
                timeInBedMinutes = 6
            ),
            epochs = flatLightEpochs,
            showScores = true
        ) as DailyWidgetState.Content

        assertFalse(state.stagesEstimated)
        assertFalse(state.efficiencyEstimated)
        assertEquals(6, state.durationMinutes)
    }
}
