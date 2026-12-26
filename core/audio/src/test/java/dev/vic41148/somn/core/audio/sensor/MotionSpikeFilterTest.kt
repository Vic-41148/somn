package dev.vic41148.somn.core.audio.sensor

import dev.vic41148.somn.core.audio.AudioCollector
import dev.vic41148.somn.core.audio.AudioEventClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 3.2 (#204): audio events that overlap a phone bump or a notification-vibration
 * burst are mattress/phone noise wearing a snore label. The overlap decision is
 * pure so the service and this test agree on exactly which events get dropped.
 */
class MotionSpikeFilterTest {

    @Test
    fun spikeInsideEventWindowOverlaps() {
        assertTrue(overlapsMotionSpike(10_000L, 12_000L, listOf(11_000L)))
    }

    @Test
    fun spikeWithinPaddingBeforeStartOverlaps() {
        assertTrue(overlapsMotionSpike(10_000L, 12_000L, listOf(9_000L)))
        assertTrue(overlapsMotionSpike(10_000L, 12_000L, listOf(9_500L)))
    }

    @Test
    fun spikeJustOutsidePaddingBeforeStartDoesNotOverlap() {
        assertFalse(overlapsMotionSpike(10_000L, 12_000L, listOf(8_999L)))
    }

    @Test
    fun spikeWithinPaddingAfterEndOverlapsButFurtherDoesNot() {
        assertTrue(overlapsMotionSpike(10_000L, 12_000L, listOf(13_000L)))
        assertFalse(overlapsMotionSpike(10_000L, 12_000L, listOf(13_001L)))
    }

    @Test
    fun noSpikesNeverOverlaps() {
        assertFalse(overlapsMotionSpike(10_000L, 12_000L, emptyList()))
    }

    @Test
    fun zeroPaddingRequiresSpikeInsideWindow() {
        assertFalse(overlapsMotionSpike(10_000L, 12_000L, listOf(9_999L), paddingMs = 0L))
        assertTrue(overlapsMotionSpike(10_000L, 12_000L, listOf(10_000L), paddingMs = 0L))
    }

    // ---- Classifier integration: the exact decision handleAudioBuffer makes ----

    private fun loudBuffer(): ShortArray {
        // True 1kHz: ~2000 zero crossings per 1s buffer, which the ZCR heuristic
        // calls TALK - the false-talk shape a buzz produced in #204.
        val sampleRate = AudioCollector.SAMPLE_RATE
        return ShortArray(sampleRate) { i ->
            (sin(2 * PI * 1_000.0 * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun suppressedEventType(spikeAtMs: Long?): String {
        val classifier = AudioEventClassifier()
        var decision: Pair<Boolean, String>? = null
        for (index in 0 until 6) {
            val buffer = if (index < 2) loudBuffer() else ShortArray(AudioCollector.SAMPLE_RATE)
            val result = classifier.processBuffer(buffer, sessionId = 1, timestampMillis = index * 1000L)
            if (result != null) {
                val event = result.first
                val spikes = listOfNotNull(spikeAtMs)
                val dropped = overlapsMotionSpike(
                    event.timestampMillis,
                    event.timestampMillis + event.durationSeconds * 1000L,
                    spikes
                )
                decision = dropped to event.type.name
            }
        }
        assertNotNull("classifier never emitted an event", decision)
        return if (decision!!.first) "DROPPED" else "SAVED:${decision.second}"
    }

    @Test
    fun mattressBumpDuringLoudAudioDropsTheEvent() {
        // The 1kHz loud burst classifies as TALK without the bump - exactly the
        // false "talking" clips a notification buzz used to produce (#204).
        assertEquals("DROPPED", suppressedEventType(spikeAtMs = 500L))
    }

    @Test
    fun loudAudioWithoutConcurrentSpikeIsSaved() {
        assertEquals("SAVED:TALK", suppressedEventType(spikeAtMs = null))
        assertEquals("SAVED:TALK", suppressedEventType(spikeAtMs = 60_000L))
    }
}
