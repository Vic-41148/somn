package dev.vic41148.somn.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * 4.10 (F11): scrollable hypnogram layout math - minimum 4dp per epoch,
 * audio-event epoch mapping, hour-boundary labels, and RTL run mirroring.
 */
class HypnogramLayoutTest {

    @Test
    fun contentWidthNeverShrinksBelowFourDpPerEpoch() {
        // 960 epochs (a full night) at 4dp = 3840dp of scrollable chart.
        assertEquals(3840f, hypnogramContentWidthDp(960, viewportWidthDp = 360f), 0.01f)
        // Short naps stay viewport-wide instead of squeezing into a sliver.
        assertEquals(360f, hypnogramContentWidthDp(40, viewportWidthDp = 360f), 0.01f)
    }

    @Test
    fun contentWidthFallsBackToEpochWidthOnDegenerateViewport() {
        // Regression: measuring the viewport inside horizontalScroll yielded an
        // infinite maxWidth, collapsing the canvas to ~0px on device. Degenerate
        // viewports must fall back to the finite epoch-driven width, never
        // Infinity/NaN/0.
        assertEquals(3840f, hypnogramContentWidthDp(960, viewportWidthDp = Float.POSITIVE_INFINITY), 0.01f)
        assertEquals(3840f, hypnogramContentWidthDp(960, viewportWidthDp = Float.NaN), 0.01f)
        assertEquals(3840f, hypnogramContentWidthDp(960, viewportWidthDp = 0f), 0.01f)
        assertEquals(160f, hypnogramContentWidthDp(40, viewportWidthDp = Float.POSITIVE_INFINITY), 0.01f)
        assertTrue(hypnogramContentWidthDp(960, viewportWidthDp = Float.POSITIVE_INFINITY).isFinite())
    }

    @Test
    fun audioEventMapsToEpochIndex() {
        val start = 1_767_841_200_000L
        assertEquals(0, audioEventEpochIndex(start, start, epochCount = 960))
        assertEquals(120, audioEventEpochIndex(start + 3_600_000L, start, epochCount = 960))
        assertEquals(959, audioEventEpochIndex(start + 959 * 30_000L + 1, start, epochCount = 960))
    }

    @Test
    fun audioEventOutsideNightHasNoIndex() {
        val start = 1_767_841_200_000L
        assertNull(audioEventEpochIndex(start - 30_000L, start, epochCount = 960))
        assertNull(audioEventEpochIndex(start + 960 * 30_000L, start, epochCount = 960))
    }

    @Test
    fun hourLabelsLandOnHourBoundaries() {
        val zone = ZoneId.of("UTC")
        val start = java.time.Instant.parse("2026-01-05T22:00:00Z").toEpochMilli()

        val labels = hypnogramHourLabels(start, epochCount = 960, zone = zone)

        // 960 epochs * 30s = 8 hours: labels at 22:00, 23:00, ... 05:00
        // (the 06:00 endpoint sits past the last epoch and is not labelled).
        assertEquals(8, labels.size)
        assertEquals("22:00", labels.first().second)
        assertEquals("23:00", labels[1].second)
        assertEquals(0f, labels.first().first, 0.0001f)
        assertEquals(120f / 960f, labels[1].first, 0.0001f)
        assertEquals("05:00", labels.last().second)
    }

    @Test
    fun hourLabelsStillEmitWhenSessionStartsOffMinuteBoundary() {
        val zone = ZoneId.of("UTC")
        // Non-zero seconds (23:14:17): epochs land at :17 and :47 all night.
        val start = java.time.Instant.parse("2026-01-05T23:14:17Z").toEpochMilli()

        val labels = hypnogramHourLabels(start, epochCount = 960, zone = zone)

        assertEquals(8, labels.size)
        assertEquals("00:00", labels.first().second)
        assertEquals("07:00", labels.last().second)
        assertTrue(labels.first().first > 0f && labels.first().first < 0.2f)
    }

    @Test
    fun hourLabelsFormat12HourWhenRequested() {
        val zone = ZoneId.of("UTC")
        val start = java.time.Instant.parse("2026-01-05T23:14:17Z").toEpochMilli()

        val labels = hypnogramHourLabels(start, epochCount = 480, zone = zone, use24h = false)

        assertEquals("12a", labels.first().second)
        assertEquals("1a", labels[1].second)
    }

    @Test
    fun runXDiffersByLayoutDirection() {
        // Run covering epochs 0..9 of 100 across 1000px.
        assertEquals(0f, hypnogramRunXPx(0, 9, 100, 1000f, rtl = false), 0.01f)
        assertEquals(900f, hypnogramRunXPx(0, 9, 100, 1000f, rtl = true), 0.01f)
        // Run covering epochs 90..99 mirrors to the left edge under RTL.
        assertEquals(0f, hypnogramRunXPx(90, 99, 100, 1000f, rtl = true), 0.01f)
        assertEquals(900f, hypnogramRunXPx(90, 99, 100, 1000f, rtl = false), 0.01f)
    }

    @Test
    fun stripHeightMatchesPlan() {
        assertEquals(20f, AUDIO_STRIP_HEIGHT_DP, 0.01f)
        assertTrue(MIN_EPOCH_WIDTH_DP >= 4f)
    }
}
