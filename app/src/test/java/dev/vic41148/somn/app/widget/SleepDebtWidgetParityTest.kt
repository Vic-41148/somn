package dev.vic41148.somn.app.widget

import android.app.Application
import android.content.Context
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SleepDebtWidgetParityTest {

    private lateinit var context: Context
    private val zone = ZoneId.of("UTC")
    private val debtUseCase = SleepDebtUseCase()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun nightEnding(
        date: LocalDate,
        wakeHour: Int = 7,
        durationMinutes: Int = 420,
        type: SessionType = SessionType.MAIN_SLEEP
    ): SleepSession {
        val end = date.atTime(wakeHour, 0).atZone(zone).toInstant().toEpochMilli()
        val start = end - durationMinutes * 60_000L
        return SleepSession(
            startTimeMillis = start,
            endTimeMillis = end,
            sleepDurationMinutes = durationMinutes,
            timeInBedMinutes = durationMinutes,
            isCompleted = true,
            sessionType = type,
            timezoneId = zone.id
        )
    }

    private fun render(state: SleepDebtWidgetState): Triple<String, Int, String> {
        val views = RemoteViews(context.packageName, R.layout.widget_sleep_debt)
        applySleepDebtWidgetState(context, views, state)
        val root = views.apply(context, FrameLayout(context))
        return Triple(
            root.findViewById<TextView>(R.id.widget_debt_value).text.toString(),
            root.findViewById<ProgressBar>(R.id.widget_debt_bar).progress,
            root.findViewById<TextView>(R.id.widget_debt_tip).text.toString()
        )
    }

    @Test
    fun normalDebt_matchesUseCaseDebtAndMonotonicRecoveryTip() {
        val today = LocalDate.of(2026, 3, 10)
        val sessions = listOf(nightEnding(today.minusDays(1), durationMinutes = 111))
        val (debt, plan) = debtUseCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)

        val state = buildSleepDebtWidgetState(
            sessions = sessions, targetMinutes = 480, zone = zone, today = today
        )
        val (value, progress, tip) = render(state)

        assertEquals(debt.totalDebtMinutes, progress)
        assertTrue(value.contains("5h 10m"))
        assertTrue(tip.contains(DailyStatsWidget.formatDuration(context, plan.additionalMinutesPerNight)))
    }

    @Test
    fun restMode_excludesSickNightsIdenticallyToHomeAndDetail() {
        val today = LocalDate.of(2026, 3, 10)
        val healthy = nightEnding(today.minusDays(1), durationMinutes = 480)
        val sick = nightEnding(today, durationMinutes = 120)
        val restSince = sick.startTimeMillis - 60_000L

        val state = buildSleepDebtWidgetState(
            sessions = listOf(healthy, sick),
            targetMinutes = 480,
            restModeSince = restSince,
            zone = zone,
            today = today
        )
        val (value, progress, tip) = render(state)

        assertEquals(0, progress)
        assertTrue(value.contains(context.getString(R.string.widget_ahead)))
        assertEquals(context.getString(R.string.widget_debt_caught_up), tip)
    }

    @Test
    fun emptyAndLegacyZeroDurationRows_showNoDataNeverAhead() {
        val today = LocalDate.of(2026, 3, 10)
        val zeroRow = nightEnding(today, durationMinutes = 0)

        for (input in listOf(emptyList(), listOf(zeroRow))) {
            val state = buildSleepDebtWidgetState(
                sessions = input, targetMinutes = 480, zone = zone, today = today
            )
            val (value, progress, tip) = render(state)

            assertEquals("--", value)
            assertEquals(0, progress)
            assertEquals(context.getString(R.string.widget_no_data), tip)
        }
    }

    @Test
    fun splitNightsOver14Rows_keepFull14DayWindow() {
        val today = LocalDate.of(2026, 3, 10)
        // 14 days * 2 split nights = 28 rows (a LIMIT 14 query would truncate the older week).
        val sessions = (0L..13L).flatMap { ago ->
            val day = today.minusDays(ago)
            listOf(
                nightEnding(day, wakeHour = 5, durationMinutes = 360),
                nightEnding(day, wakeHour = 8, durationMinutes = 60)
            )
        }
        val (debt, _) = debtUseCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)
        val state = buildSleepDebtWidgetState(
            sessions = sessions, targetMinutes = 480, zone = zone, today = today
        )
        val (_, progress, _) = render(state)

        assertEquals(14, debt.dailyBreakdown.count { it.hasData })
        assertEquals(debt.totalDebtMinutes.coerceIn(0, SleepDebtWidget.BAR_MAX), progress)
    }
}
