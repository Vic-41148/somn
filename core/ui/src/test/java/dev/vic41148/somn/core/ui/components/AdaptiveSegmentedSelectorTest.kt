package dev.vic41148.somn.core.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveSegmentedSelectorTest {

    @Test
    fun shouldWrapSegmentedLabels_switchesToFlowAtFontScale2OrNarrowWidth() {
        // Normal scale with plenty of segment room uses SingleChoiceSegmentedButtonRow.
        assertFalse(
            shouldWrapSegmentedLabels(
                maxLabelWidthPx = 120f,
                segmentWidthPx = 300f,
                segmentPaddingPx = 72f,
                fontScale = 1.0f
            )
        )
        // Enlarged accessibility font scale (e.g. 2.0) wraps cleanly so "12-hour"/"24-hour" never break mid-word.
        assertTrue(
            shouldWrapSegmentedLabels(
                maxLabelWidthPx = 120f,
                segmentWidthPx = 300f,
                segmentPaddingPx = 72f,
                fontScale = 2.0f
            )
        )
        // Even at 1.0x, overly long translated labels that exceed segment text budget wrap instead of breaking mid-word.
        assertTrue(
            shouldWrapSegmentedLabels(
                maxLabelWidthPx = 250f,
                segmentWidthPx = 280f,
                segmentPaddingPx = 72f,
                fontScale = 1.0f
            )
        )
    }
}
