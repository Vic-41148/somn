package dev.vic41148.somn.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendAxisRangeTest {

    @Test
    fun boundedPercentSeriesNeverExceeds100() {
        // Regression: a 0..100 efficiency series got a phantom 150 gridline
        // from nice-number padding.
        val (min, max, _) = trendAxisNiceRange(minVal = 0f, maxVal = 100f, yMaxBound = 100f)
        assertEquals(0f, min, 0.01f)
        assertEquals(100f, max, 0.01f)
    }

    @Test
    fun boundedScoreSeriesStillStartsAtNiceFloor() {
        val (min, max, _) = trendAxisNiceRange(minVal = 30f, maxVal = 75f, yMaxBound = 100f)
        assertEquals(20f, min, 0.01f)
        assertTrue("max $max must be <= 100", max <= 100f)
    }

    @Test
    fun unboundedSeriesKeepsNiceNumberPadding() {
        val (_, max, _) = trendAxisNiceRange(minVal = 0f, maxVal = 100f, yMaxBound = null)
        assertEquals(150f, max, 0.01f)
    }

    @Test
    fun boundBelowDataIsIgnored() {
        val (_, max, _) = trendAxisNiceRange(minVal = 0f, maxVal = 120f, yMaxBound = 100f)
        assertTrue(max > 100f)
    }

    @Test
    fun nonFiniteBoundsFallBackToUnitAxis() {
        // A NaN point used to poison span/step and crash the caller at
        // ((niceMax - niceMin) / step).roundToInt().
        val nanRange = trendAxisNiceRange(minVal = Float.NaN, maxVal = 50f, yMaxBound = 100f)
        assertTrue(nanRange.first.isFinite())
        assertTrue(nanRange.second.isFinite())
        assertTrue(nanRange.third.isFinite())
        val infRange = trendAxisNiceRange(minVal = 0f, maxVal = Float.POSITIVE_INFINITY, yMaxBound = null)
        assertTrue(infRange.first.isFinite())
        assertTrue(infRange.second.isFinite())
        assertTrue(infRange.third.isFinite())
        // The caller-side line count must stay computable for the fallback.
        val lines = ((nanRange.second - nanRange.first) / nanRange.third).let {
            if (it.isFinite()) kotlin.math.round(it).toInt() else -1
        }
        assertEquals(3, lines)
    }
}
