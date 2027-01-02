package dev.vic41148.somn.app.widget

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RhythmWidgetParityTest {

    private lateinit var context: Context
    private val utc = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 6)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun session(
        wake: LocalDate,
        type: SessionType = SessionType.MAIN_SLEEP,
        durationMinutes: Int = 420,
        score: Int = 85,
        timeInBedMinutes: Int = durationMinutes
    ) = SleepSession(
        startTimeMillis = wake.minusDays(1).atTime(23, 0).atZone(utc).toInstant().toEpochMilli(),
        endTimeMillis = wake.atTime(7, 0).atZone(utc).toInstant().toEpochMilli(),
        sleepDurationMinutes = durationMinutes,
        timeInBedMinutes = timeInBedMinutes,
        sleepScore = score,
        isCompleted = true,
        sessionType = type
    )

    private fun stateOf(
        sessions: List<SleepSession>,
        showScores: Boolean = true,
        targetSleepMinutes: Int = 480,
        excludeSinceMillis: Long? = null
    ) = buildRhythmWidgetState(sessions, utc, today, showScores, targetSleepMinutes, excludeSinceMillis)

    private fun barColorCount(bitmap: Bitmap, index: Int, color: Int): Int {
        val slot = bitmap.width / 7f
        val centerX = (slot * index + slot / 2f).toInt()
        return (0 until bitmap.height).count { bitmap.getPixel(centerX, it) == color }
    }

    @Test
    fun buildState_windowDedupAndRestMode_matchHomeRhythm() {
        // Split night waking yesterday dedupes to its longest block; the sick
        // night waking today starts on/after the Rest Mode boundary and drops
        // out with everything from that boundary onward.
        val shortBlock = session(today.minusDays(1), durationMinutes = 180, score = 50)
        val longBlock = session(today.minusDays(1), durationMinutes = 420, score = 90)
        val healthy = session(today.minusDays(2))
        val sick = session(today)
        val outside = session(today.minusDays(7))
        val future = session(today.plusDays(1))

        val state = stateOf(
            sessions = listOf(shortBlock, longBlock, healthy, sick, outside, future),
            excludeSinceMillis = sick.startTimeMillis
        )

        assertEquals(7, state.bars.size)
        // Yesterday (deduped split) + today-2 only: the sick Rest Mode night,
        // the today-7 wake and the future wake are all out of the window.
        assertEquals(2, state.logged)
        assertFalse(state.bars.last().hasSession)
        assertEquals(420f / 480f, state.bars[5].fraction, 0.0001f)
        assertEquals(90, state.bars[5].score)
        assertFalse(state.bars[0].hasSession)
    }

    @Test
    fun buildState_fractionUsesCappedDurationOverProfileTarget() {
        val inflated = session(today, durationMinutes = 480, timeInBedMinutes = 360)

        assertEquals(
            0.5f,
            stateOf(listOf(inflated), targetSleepMinutes = 720).bars.last().fraction,
            0.0001f
        )
        assertEquals(
            1.0f,
            stateOf(listOf(inflated), targetSleepMinutes = 360).bars.last().fraction,
            0.0001f
        )
    }

    @Test
    fun buildState_diaryAndUnscoredBarsAreNeutralSensorBarsAreNot() {
        val diary = session(today, type = SessionType.DIARY, score = 85)
        val unscored = session(today.minusDays(1), score = 0)
        val sensor = session(today.minusDays(2), score = 85)
        val shift = session(today.minusDays(3), type = SessionType.SHIFT, score = 85)
        val sessions = listOf(diary, unscored, sensor, shift)

        val bars = stateOf(sessions, showScores = true).bars

        assertTrue(bars[6].hasSession && bars[6].neutralColor)
        assertTrue(bars[5].hasSession && bars[5].neutralColor)
        assertTrue(bars[4].hasSession && !bars[4].neutralColor)
        assertTrue(bars[3].hasSession && !bars[3].neutralColor)
        assertFalse(bars[0].hasSession)

        val hidden = stateOf(sessions, showScores = false).bars
        assertTrue(hidden[4].neutralColor)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun drawWeekBars_diaryBarWearsNeutralColorNotScoreColor() {
        val diary = session(today, type = SessionType.DIARY, score = 95)
        val sensor = session(today.minusDays(1), score = 85)
        val state = stateOf(listOf(diary, sensor))

        val bitmap = WidgetCharts.drawWeekBars(context, state.bars, night = false, neutral = false)

        // Score 85 is the green tier; the diary bar at the same score must not wear it.
        assertTrue(barColorCount(bitmap, 5, 0xFF43A047.toInt()) > 0)
        assertTrue(barColorCount(bitmap, 6, 0xFF2563EB.toInt()) > 0)
        assertEquals(0, barColorCount(bitmap, 6, 0xFF43A047.toInt()))
        // Absent day wears neither color (its few-pixel grey nub is fully
        // anti-alias-blended at this density, so no exact grey pixel exists).
        assertEquals(0, barColorCount(bitmap, 0, 0xFF43A047.toInt()))
        assertEquals(0, barColorCount(bitmap, 0, 0xFF2563EB.toInt()))
    }

    @Test
    fun rhythmCountText_pluralizesOneNight() {
        assertEquals("1/7 night", rhythmWidgetCountText(context, 1))
        assertEquals("2/7 nights", rhythmWidgetCountText(context, 2))
        assertEquals("0/7 nights", rhythmWidgetCountText(context, 0))
    }

    private fun renderWeekly(stats: WeeklyWidgetStats?, showScores: Boolean, failed: Boolean): View {
        val views = RemoteViews(context.packageName, R.layout.widget_weekly_stats)
        applyWeeklyStatsWidgetState(context, context, views, stats, showScores, failed)
        return views.apply(context, FrameLayout(context))
    }

    @Test
    fun weeklyStats_showScoresFalseHidesRingWhenPopulated() {
        val root = renderWeekly(
            WeeklyWidgetStats(nights = 2, avgMinutes = 450, avgScore = 88, bestScore = 88),
            showScores = false,
            failed = false
        )

        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_weekly_ring_container).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_weekly_score).visibility)
        assertEquals("", root.findViewById<TextView>(R.id.widget_weekly_best).text.toString())
        assertTrue(root.findViewById<TextView>(R.id.widget_weekly_avg).text.toString().isNotBlank())
    }

    @Test
    fun weeklyStats_showScoresFalseHidesRingWhenEmptyAndOnError() {
        val empty = renderWeekly(null, showScores = false, failed = false)
        val error = renderWeekly(null, showScores = false, failed = true)

        for (root in listOf(empty, error)) {
            assertEquals(View.GONE, root.findViewById<View>(R.id.widget_weekly_ring_container).visibility)
            assertEquals(View.GONE, root.findViewById<View>(R.id.widget_weekly_ring).visibility)
            assertEquals(View.GONE, root.findViewById<View>(R.id.widget_weekly_score).visibility)
            assertEquals("", root.findViewById<TextView>(R.id.widget_weekly_score).text.toString())
        }
    }

    @Test
    fun weeklyStats_scoresOnEmptyShowsDashesAndDiaryOnlyShowsEmDash() {
        val empty = renderWeekly(null, showScores = true, failed = false)
        assertEquals(View.VISIBLE, empty.findViewById<View>(R.id.widget_weekly_ring_container).visibility)
        assertEquals("--", empty.findViewById<TextView>(R.id.widget_weekly_score).text.toString())

        val diaryOnly = renderWeekly(
            WeeklyWidgetStats(nights = 1, avgMinutes = 420, avgScore = null, bestScore = null),
            showScores = true,
            failed = false
        )
        assertEquals("—", diaryOnly.findViewById<TextView>(R.id.widget_weekly_score).text.toString())
    }
}
