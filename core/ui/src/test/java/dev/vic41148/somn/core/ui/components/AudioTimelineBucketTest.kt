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
}
