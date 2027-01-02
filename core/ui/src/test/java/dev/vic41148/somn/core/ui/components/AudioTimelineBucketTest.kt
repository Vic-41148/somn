package dev.vic41148.somn.core.ui.components

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTimelineBucketTest {

    private val start = 1_700_000_000_000L
    private val duration = 8 * 60 * 60 * 1000L // one full night

    private fun event(id: Long, offsetMillis: Long, decibels: Int) = AudioEvent(
        id = id,
        sessionId = 1L,
        timestampMillis = start + offsetMillis,
        durationSeconds = 2,
        type = AudioEventType.SNORE,
        intensityDecibels = decibels
    )

    @Test
    fun `at or under the cap every event is drawn`() {
        val events = (0 until 240).map { event(it.toLong(), it * 1000L, 60) }
        assertEquals(events, bucketTimelineEvents(events, start, duration))
    }

    @Test
    fun `over the cap only the loudest event per bucket draws`() {
        // 1000 events spread over the night; intensities cycle so each bucket's loudest
        // is identifiable. The single loudest event overall must survive bucketing.
        val events = (0 until 1000).map { i ->
            event(i.toLong(), i * duration / 1000, decibels = 50 + (i % 40))
        }
        val loudest = events.maxBy { it.intensityDecibels }

        val drawn = bucketTimelineEvents(events, start, duration)

        assertTrue("drawn ${drawn.size} bars, cap is 240", drawn.size <= 240)
        assertTrue("loudest event must be drawn", drawn.any { it.id == loudest.id })
    }

    @Test
    fun `bucket count scales with canvas width`() {
        // F-4: a ~970px canvas at 2px per bar buckets to ~485, not a fixed 240.
        assertEquals(485, timelineBucketCount(970f))
        assertEquals(240, timelineBucketCount(0f))
        assertTrue(timelineBucketCount(970f) > timelineBucketCount(320f))
        assertTrue(timelineBucketCount(Float.POSITIVE_INFINITY) == 240)
    }

    @Test
    fun `dense timelines drop the wide bar floor to a hairline`() {
        val normalMin = 18f // 6dp at 3x density
        // Sparse: allocated column wider than the floor keeps the floor.
        assertEquals(normalMin, timelineMinBarWidthPx(60f, normalMin), 0.01f)
        // Dense (288 events on a 970px canvas): 2px hairlines, no overdraw wall.
        assertEquals(2f, timelineMinBarWidthPx(970f / 288f, normalMin), 0.01f)
    }

    @Test
    fun `selected event is retained even when it is not its bucket loudest`() {
        // 300 events in the first bucket alone: every one but the selected is louder.
        val selected = event(id = 999L, offsetMillis = 1000L, decibels = 51)
        val events = (0 until 300).map { event(it.toLong(), it * 10L, decibels = 90) } + selected

        val drawn = bucketTimelineEvents(events, start, duration, selectedEventId = 999L)

        assertTrue(
            "selected event must always be drawn",
            drawn.any { it.id == 999L }
        )
    }

    @Test
    fun `swimlane bin count stays calm within 20 to 40 and handles degenerate widths`() {
        assertEquals(32, swimlaneBinCount(0f))
        assertEquals(32, swimlaneBinCount(Float.NaN))
        assertEquals(20, swimlaneBinCount(80f))
        assertEquals(32, swimlaneBinCount(272f))
        assertEquals(38, swimlaneBinCount(324f))
        assertEquals(40, swimlaneBinCount(900f))
    }

    @Test
    fun `swimlane bar height uses global density with sparse floor`() {
        assertEquals(0f, swimlaneBarHeightFraction(0, 14), 0.001f)
        // Sparse night: ceiling floors at 4 so 1 event renders calm mid-height, not 100%.
        val sparseSingle = swimlaneBarHeightFraction(1, 1)
        assertTrue("expected sparse single < 0.5, got $sparseSingle", sparseSingle in 0.35f..0.45f)
        // Dense night: smaller bin stays strictly shorter than larger bin across lanes.
        val densePeak = swimlaneBarHeightFraction(14, 14)
        val denseSmall = swimlaneBarHeightFraction(3, 14)
        assertEquals(1f, densePeak, 0.001f)
        assertTrue(denseSmall < densePeak && denseSmall > 0.2f)
    }

    @Test
    fun `binSwimlaneEvents orders selected then clip-bearing loudest first and preserves totals`() {
        val binCount = 32
        val events = (0 until 200).map { i ->
            AudioEvent(
                id = i.toLong(),
                sessionId = 1L,
                timestampMillis = start + (i * duration / 200L),
                durationSeconds = 3,
                type = AudioEventType.SNORE,
                intensityDecibels = 45 + (i % 35),
                clipPath = if (i == 2) "/tmp/clip.wav" else null
            )
        }
        val binsNoSelection = binSwimlaneEvents(events, start, duration, binCount)
        assertTrue(binsNoSelection.size <= binCount)
        assertEquals(200, binsNoSelection.sumOf { it.count })
        val clipBin = binsNoSelection.first { it.hasClip }
        assertEquals(1, clipBin.playableCount)
        assertEquals(2L, clipBin.representativeEvent.id)

        val binsWithSelection = binSwimlaneEvents(
            events = events,
            sessionStartTime = start,
            sessionDurationMillis = duration,
            binCount = binCount,
            selectedEventId = 1L
        )
        val selectedBin = binsWithSelection.first { it.containsSelected }
        assertEquals(1L, selectedBin.representativeEvent.id)
        assertEquals(2L, selectedBin.events[1].id)
    }

    @Test
    fun `computeAudioAxisTicks aligns to whole hours and prunes edge collisions`() {
        val zone = java.time.ZoneOffset.UTC
        val startMs = java.time.ZonedDateTime.of(2027, 1, 1, 13, 4, 0, 0, zone).toInstant().toEpochMilli()
        val nineHours = 9L * 3_600_000L + 60_000L
        val ticks = computeAudioAxisTicks(
            sessionStartTime = startMs,
            sessionDurationMillis = nineHours,
            plotWidthDp = 324f,
            zone = zone,
            use24h = true
        )
        assertTrue("expected interior whole-hour ticks, got $ticks", ticks.isNotEmpty())
        assertTrue(ticks.all { (frac, _) -> frac in 0.10f..0.90f })
        assertTrue(ticks.any { (_, label) -> label == "16:00" })
        assertTrue(ticks.any { (_, label) -> label == "18:00" })
        assertTrue(ticks.any { (_, label) -> label == "20:00" })
    }

    @Test
    fun `findNearestBinIndex mirrors correctly in RTL and returns null when far away`() {
        val bins = listOf(
            AudioTimelineBin(
                binIndex = 0,
                startMillis = start,
                endMillis = start + 1000L,
                events = listOf(event(1L, 100L, 55)),
                maxDecibels = 55,
                playableCount = 0,
                containsSelected = false
            )
        )
        // LTR: bin 0 is at left edge
        assertEquals(0, findNearestBinIndex(tapX = 5f, plotWidthPx = 320f, binCount = 32, bins = bins, maxSnapPx = 24f, rtl = false))
        assertEquals(null, findNearestBinIndex(tapX = 315f, plotWidthPx = 320f, binCount = 32, bins = bins, maxSnapPx = 24f, rtl = false))
        // RTL: bin 0 is mirrored to right edge
        assertEquals(0, findNearestBinIndex(tapX = 315f, plotWidthPx = 320f, binCount = 32, bins = bins, maxSnapPx = 24f, rtl = true))
        assertEquals(null, findNearestBinIndex(tapX = 5f, plotWidthPx = 320f, binCount = 32, bins = bins, maxSnapPx = 24f, rtl = true))
    }
}
