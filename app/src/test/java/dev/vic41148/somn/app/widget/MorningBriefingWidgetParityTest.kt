package dev.vic41148.somn.app.widget

import android.app.Application
import android.content.Context
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.vic41148.somn.app.R
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.ActivityDeviation
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import dev.vic41148.somn.core.domain.usecase.assessReadiness
import dev.vic41148.somn.core.domain.usecase.buildOutlook
import dev.vic41148.somn.core.domain.usecase.isMorningBriefingHour
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MorningBriefingWidgetParityTest {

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
        score: Int = 82,
        type: SessionType = SessionType.MAIN_SLEEP
    ): SleepSession {
        val end = date.atTime(wakeHour, 0).atZone(zone).toInstant().toEpochMilli()
        val start = end - durationMinutes * 60_000L
        return SleepSession(
            startTimeMillis = start,
            endTimeMillis = end,
            sleepDurationMinutes = durationMinutes,
            timeInBedMinutes = durationMinutes,
            sleepScore = score,
            isCompleted = true,
            sessionType = type,
            timezoneId = zone.id
        )
    }

    private fun render(state: MorningBriefingWidgetState): Pair<String, String> {
        val views = RemoteViews(context.packageName, R.layout.widget_morning_briefing)
        applyMorningBriefingWidgetState(context, views, state)
        val root = views.apply(context, FrameLayout(context))
        val score = root.findViewById<TextView>(R.id.widget_score).text.toString()
        val insight = root.findViewById<TextView>(R.id.widget_insight).text.toString()
        return score to insight
    }

    @Test
    fun normalNight_displaysReadinessScoreAndMatchesHomeOutlookAcrossAllHours() {
        val today = LocalDate.of(2026, 3, 10)
        val sessions = listOf(
            nightEnding(today.minusDays(2), durationMinutes = 360, score = 70),
            nightEnding(today.minusDays(1), durationMinutes = 360, score = 70),
            nightEnding(today, durationMinutes = 360, score = 95)
        )
        val activity = ActivityDeviation(priorDaySteps = 11_000, priorDayActiveMinutes = 50)
        val (debt, plan) = debtUseCase.calculate(sessions, targetSleepMinutes = 480, zone = zone, today = today)

        for (hour in listOf(1, 7, 14, 23)) {
            val now = today.atTime(hour, 5).atZone(zone).toInstant().toEpochMilli()
            val expectedReadiness = assessReadiness(
                sessions = sessions, debt = debt, activity = activity,
                nowMillis = now, targetSleepMinutes = 480, zone = zone
            )!!
            val expectedOutlook = buildOutlook(
                readiness = expectedReadiness,
                debt = debt,
                correlationInsight = null,
                recoveryMinutesHint = plan.additionalMinutesPerNight.takeIf { it > 0 },
                isMorning = isMorningBriefingHour(hour),
                activity = activity,
                zone = zone,
                locale = Locale.ENGLISH
            )

            val state = buildMorningBriefingWidgetState(
                sessions = sessions,
                targetMinutes = 480,
                activity = activity,
                showScores = true,
                nowMillis = now,
                zone = zone,
                locale = Locale.ENGLISH
            )
            val (scoreText, insightText) = render(state)

            // Must display readiness score, NOT last session's sleepScore (95).
            assertEquals(expectedReadiness.score.toString(), scoreText)
            assertFalse(scoreText == "95")
            assertEquals(expectedOutlook, insightText)
        }
    }

    @Test
    fun flat111MinNight_rendersCappedRestScore33NotSleepScore63() {
        val today = LocalDate.of(2026, 3, 10)
        val soakNight = nightEnding(today.minusDays(1), wakeHour = 2, durationMinutes = 111, score = 63)
        val now = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

        val state = buildMorningBriefingWidgetState(
            sessions = listOf(soakNight),
            targetMinutes = 480,
            nowMillis = now,
            zone = zone,
            locale = Locale.ENGLISH
        )
        val (scoreText, insightText) = render(state)

        assertEquals("33", scoreText)
        assertTrue(insightText.contains("Recovery day"))
    }

    @Test
    fun restMode_excludesSickNightsAndUsesRestModeMorningCopy() {
        val today = LocalDate.of(2026, 3, 10)
        val healthy = nightEnding(today.minusDays(1), wakeHour = 14, durationMinutes = 480, score = 88)
        val sick = nightEnding(today, wakeHour = 7, durationMinutes = 120, score = 30)
        val restSince = sick.startTimeMillis - 60_000L
        val now = today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

        val state = buildMorningBriefingWidgetState(
            sessions = listOf(healthy, sick),
            targetMinutes = 480,
            restModeSince = restSince,
            nowMillis = now,
            zone = zone,
            locale = Locale.ENGLISH
        )
        val (scoreText, insightText) = render(state)

        // Sick night excluded -> healthy 8h night drives score, not capped 33.
        assertFalse(scoreText == "33")
        assertTrue(insightText.contains("Rest Mode is on"))
    }

    @Test
    fun showScoresFalse_hidesNumberWhileKeepingInsight() {
        val today = LocalDate.of(2026, 3, 10)
        val night = nightEnding(today, durationMinutes = 480, score = 88)
        val now = today.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()

        val state = buildMorningBriefingWidgetState(
            sessions = listOf(night),
            targetMinutes = 480,
            showScores = false,
            nowMillis = now,
            zone = zone
        )
        val (scoreText, insightText) = render(state)

        assertEquals("--", scoreText)
        assertTrue(insightText.isNotBlank())
    }

    @Test
    fun staleNightBeyond36h_rendersDashesAndFallbackInsight() {
        val today = LocalDate.of(2026, 3, 10)
        val stale = nightEnding(today.minusDays(5), durationMinutes = 111, score = 63)
        val now = today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

        val state = buildMorningBriefingWidgetState(
            sessions = listOf(stale),
            targetMinutes = 480,
            nowMillis = now,
            zone = zone
        )
        val (scoreText, insightText) = render(state)

        assertEquals("--", scoreText)
        assertTrue(insightText.contains("Track tonight"))
    }

    @Test
    fun zeroPrimaryNights_rendersEmptyState() {
        val now = LocalDateTime.of(2026, 3, 10, 9, 0).atZone(zone).toInstant().toEpochMilli()
        val state = buildMorningBriefingWidgetState(
            sessions = emptyList(),
            targetMinutes = 480,
            nowMillis = now,
            zone = zone
        )
        val (scoreText, insightText) = render(state)

        assertEquals("--", scoreText)
        assertEquals(context.getString(R.string.widget_briefing_empty), insightText)
    }
}
