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
    fun audioMarkerFractionUsesTrueTimestampsNotUniformIndex() {
        // F-4: a burst of 10 epochs in the first 34s shifts every later epoch
        // ~4 minutes earlier than its uniform index position. The marker for an
        // event inside epoch 200 must land inside epoch 200's true-time range,
        // not its index range (drift was up to 6.5 min on the audited night).
        val start = 1_767_841_200_000L
        val timestamps = mutableListOf<Long>()
        var cursor = start
        // Burst: 10 epochs compressed into 34s.
        repeat(10) { timestamps += cursor; cursor += 3_400L }
        // Regular 30s cadence afterwards.
        while (timestamps.size < 300) {
            timestamps += cursor
            cursor += 30_000L
        }
        val spanEnd = timestamps.last() + 30_000L

        val targetIndex = 200
        val eventMillis = timestamps[targetIndex] + 10_000L
        val range = hypnogramEpochRangeFraction(targetIndex, timestamps, start, spanEnd)!!
        val marker = hypnogramTimeFraction(eventMillis, start, spanEnd)!!

        assertTrue(
            "marker $marker must be inside epoch range $range",
            marker >= range.first && marker <= range.second
        )
        // And it must differ materially from the old uniform-index position.
        val uniform = (targetIndex + 0.5f) / timestamps.size
        assertTrue(
            "true-time fraction must not equal uniform index fraction",
            kotlin.math.abs(marker - uniform) > 0.003f
        )
    }

    @Test
    fun hourLabelsForSpanLandOnRealHourBoundaries() {
        val zone = ZoneId.of("UTC")
        val start = java.time.Instant.parse("2026-01-05T22:00:00Z").toEpochMilli()
        // Real span is 7h58m (394min night), not 8h of assumed 30s epochs.
        val end = start + 394L * 60_000L

        val labels = hypnogramHourLabelsForSpan(start, end, zone)

        assertEquals("22:00", labels.first().second)
        assertEquals(0f, labels.first().first, 0.0001f)
        // Last boundary inside a 394min span is 04:00, 6h into the span.
        assertEquals("04:00", labels.last().second)
        assertEquals(6f * 60f / 394f, labels.last().first, 0.001f)
    }

    @Test
    fun timeFractionRejectsDegenerateSpans() {
        assertNull(hypnogramTimeFraction(100L, 100L, 100L))
        assertNull(hypnogramTimeFraction(50L, 100L, 200L))
        assertNull(hypnogramTimeFraction(250L, 100L, 200L))
        assertEquals(0.5f, hypnogramTimeFraction(150L, 100L, 200L)!!, 0.0001f)
    }

    @Test
    fun stripHeightMatchesPlan() {
        assertEquals(20f, AUDIO_STRIP_HEIGHT_DP, 0.01f)
        assertTrue(MIN_EPOCH_WIDTH_DP >= 4f)
    }
}
