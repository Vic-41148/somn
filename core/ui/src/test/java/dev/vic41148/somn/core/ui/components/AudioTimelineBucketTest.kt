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
