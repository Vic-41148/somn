package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 4.9 (F10, D7): the clinician PDF carries a 30-night summary plus an explicit
 * Methods & Limitations page. Wording is a safety feature: phone estimates are
 * never presented as polysomnography, and breathing pauses are reported as
 * observed pauses >= 10s - never as an AHI.
 */
class ClinicianReportTest {

    private fun session(
        startMillis: Long,
        durationMinutes: Int = 420,
        score: Int = 80
    ): SleepSession = SleepSession(
        startTimeMillis = startMillis,
        endTimeMillis = startMillis + durationMinutes * 60_000L,
        sleepDurationMinutes = durationMinutes,
        sleepEfficiency = 91f,
        sleepScore = score,
        isCompleted = true
    )

    @Test
    fun summaryCapsAtThirtyNights() {
        val base = 1_767_841_200_000L
        val sessions = (0 until 45).map { index ->
            session(base + index * 24 * 60 * 60 * 1000L)
        }

        val model = toClinicianPdfModel(sessions, locale = Locale.US)
        val summarySection = model.sections.first { it.heading.contains("30-night") }

        // One row per night in the window, capped at 30.
        assertEquals(30, summarySection.rows.size)
    }

    @Test
    fun incompleteSessionsAreExcluded() {
        val base = 1_767_841_200_000L
        val sessions = listOf(
            session(base),
            session(base + 86_400_000L).copy(isCompleted = false)
        )

        val model = toClinicianPdfModel(sessions, locale = Locale.US)
        val summarySection = model.sections.first { it.heading.contains("30-night") }

        assertEquals(1, summarySection.rows.size)
    }

    @Test
    fun methodsPageStatesNotPsgAndObservedPausesNeverAhi() {
        val model = toClinicianPdfModel(
            listOf(session(1_767_841_200_000L)), locale = Locale.US
        )
        val methods = model.sections.first { it.heading.contains("Methods") }
        val allText = methods.rows.joinToString(" ") { "${it.first} ${it.second}" }

        assertTrue(allText, allText.contains("not polysomnography"))
        assertTrue(allText, allText.contains(">= 10s"))
        assertTrue(allText, allText.contains("never reports an AHI"))
    }

    @Test
    fun russianMethodsKeepTheNeverAhiGuardrail() {
        val model = toClinicianPdfModel(
            listOf(session(1_767_841_200_000L)), locale = Locale("ru")
        )
        val methods = model.sections.first { it.heading.contains("Метод") }
        val allText = methods.rows.joinToString(" ") { "${it.first} ${it.second}" }

        assertTrue(allText, allText.contains(">= 10s"))
        assertTrue(allText, allText.contains("AHI"))
        assertTrue(allText, allText.contains("полисомнограф"))

        val summarySection = model.sections.first { it.heading.contains("30 ноч") }
        val rowText = summarySection.rows.joinToString(" ") { it.second }
        assertTrue(rowText, rowText.contains("оценка 80"))
        assertTrue(rowText, !rowText.contains("score 80"))
    }

    @Test
    fun scoresOmittedWhenScoreDisplayIsOff() {
        val model = toClinicianPdfModel(
            listOf(session(1_767_841_200_000L)),
            includeScores = false,
            locale = Locale.US
        )
        val summarySection = model.sections.first { it.heading.contains("30-night") }
        val rowText = summarySection.rows.joinToString(" ") { it.second }

        assertTrue(rowText, !rowText.contains("score 80"))
        assertTrue(rowText.contains("91"))
    }
}
