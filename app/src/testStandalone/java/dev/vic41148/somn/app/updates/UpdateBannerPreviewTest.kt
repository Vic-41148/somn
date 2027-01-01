package dev.vic41148.somn.app.updates

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateBannerPreviewTest {

    @Test
    fun stripsHeadingMarkersFromNightlyPreviewSticky() {
        // Regression: the banner showed the raw markdown first line
        // ("## Somn nightly preview") to users.
        assertEquals(
            "Somn nightly preview",
            releaseNotesPreview("## Somn nightly preview\n")
        )
    }

    @Test
    fun skipsBlankLinesAndStripsBulletsCodeAndBold() {
        val notes = "\n\n## What's new\n\n- **Faster** `sonar` start\n* Second line\n"
        assertEquals("What's new Faster sonar start", releaseNotesPreview(notes))
    }

    @Test
    fun takesOnlyFirstTwoMeaningfulLinesCapped() {
        val notes = "One\nTwo\nThree\nFour"
        assertEquals("One Two", releaseNotesPreview(notes))
        assertEquals(140, releaseNotesPreview("x".repeat(500)).length)
    }

    @Test
    fun emptyNotesYieldEmptyPreview() {
        assertEquals("", releaseNotesPreview(""))
        assertEquals("", releaseNotesPreview("\n\n  \n"))
    }
}
