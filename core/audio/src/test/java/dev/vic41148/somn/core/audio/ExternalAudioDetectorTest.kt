package dev.vic41148.somn.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ExternalAudioDetectorTest {

    private val sampleRate = AudioCollector.SAMPLE_RATE

    @Test
    fun `short buffer under one second returns zero`() {
        val short = ShortArray(sampleRate / 2) { 1000 }
        assertEquals(0f, ExternalAudioDetector.computeSyllabicModulationIndex(short, sampleRate), 0.0001f)
    }

    @Test
    fun `silent buffer returns zero`() {
        val silence = ShortArray(sampleRate * 2)
        assertEquals(0f, ExternalAudioDetector.computeSyllabicModulationIndex(silence, sampleRate), 0.0001f)
    }

    @Test
    fun `steady tone has low syllabic modulation index`() {
        val tone = ShortArray(sampleRate * 2) { i ->
            (sin(2.0 * PI * 200.0 * i / sampleRate) * 0.4 * Short.MAX_VALUE).toInt().toShort()
        }
        val index = ExternalAudioDetector.computeSyllabicModulationIndex(tone, sampleRate)
        assertTrue("expected steady tone index < 0.25, got $index", index < 0.25f)
    }

    @Test
    fun `four hertz amplitude modulated speech-like signal scores high`() {
        val modulated = ShortArray(sampleRate * 3) { i ->
            val t = i.toDouble() / sampleRate
            val envelope = 0.5 * (1.0 + sin(2.0 * PI * 4.0 * t))
            (sin(2.0 * PI * 250.0 * t) * envelope * 0.5 * Short.MAX_VALUE).toInt().toShort()
        }
        val index = ExternalAudioDetector.computeSyllabicModulationIndex(modulated, sampleRate)
        assertTrue("expected 4 Hz modulated signal index >= 0.55, got $index", index >= 0.55f)
    }

    @Test
    fun `consumeEpochAudioMarginDb returns null before warmup and resets after read`() {
        val classifier = AudioEventClassifier()
        val fan = ShortArray(sampleRate) { i ->
            (sin(2.0 * PI * 120.0 * i / sampleRate) * 0.024 * Short.MAX_VALUE).toInt().toShort()
        }
        // Before 15s (60 * 250ms sub-windows) the adaptive floor is not yet ready.
        for (sec in 0 until 10) {
            classifier.processBuffer(fan, sessionId = 1, timestampMillis = sec * 1000L)
        }
        assertNull(classifier.consumeEpochAudioMarginDb())

        // Run past warm-up so noiseFloor.isReady becomes true and margins accumulate.
        for (sec in 10 until 22) {
            classifier.processBuffer(fan, sessionId = 1, timestampMillis = sec * 1000L)
        }
        val margin = classifier.consumeEpochAudioMarginDb()
        assertNotNull(margin)
        assertNull("expected accumulator reset on consume", classifier.consumeEpochAudioMarginDb())
    }
}
