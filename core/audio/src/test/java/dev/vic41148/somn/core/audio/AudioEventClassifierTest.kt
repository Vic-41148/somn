package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AudioEventClassifierTest {

    private val sampleRate = AudioCollector.SAMPLE_RATE

    // Full-scale-ish 1kHz sine ≈ 81dB RMS, well above the 45dB "loud" threshold so every
    // buffer is treated as loud.
    private fun loudBuffer(): ShortArray = ShortArray(sampleRate) { i ->
        (sin(2 * PI * (i % sampleRate) / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
    }

    private fun quietBuffer(): ShortArray = ShortArray(sampleRate) // silence ≈ 0dB

    private fun feedBuffers(
        classifier: AudioEventClassifier,
        n: Int,
        make: (Int) -> ShortArray
    ): List<AudioEventType> {
        val types = mutableListOf<AudioEventType>()
        for (i in 0 until n) {
            classifier.processBuffer(make(i), sessionId = 1, timestampMillis = i * 1000L)?.let {
                types += it.first.type
            }
        }
        return types
    }

    @Test
    fun shortLoudBurstFollowedByQuiet_stillEmitsSingleEvent() {
        val c = AudioEventClassifier()
        // 2s of loud audio then silence -> one event, emitted only after the 4-buffer
        // quiet hangover passes (a single quiet frame no longer closes the event).
        val types = feedBuffers(c, 6) { i -> if (i < 2) loudBuffer() else quietBuffer() }
        assertEquals(1, types.size)
    }

    @Test
    fun loudBurstsSeparatedByShortQuietGap_mergeIntoOneEvent() {
        val c = AudioEventClassifier()
        // Snore breaths: loud, 2s quiet, loud again. The hangover must keep this as ONE
        // event per bout instead of one event (and clip) per breath.
        val types = feedBuffers(c, 11) { i ->
            if (i < 2 || (i in 4..5)) loudBuffer() else quietBuffer()
        }
        assertEquals(1, types.size)
    }

    @Test
    fun sustainedLoudAudio_flushesPeriodicEventsInsteadOfNothing() {
        val c = AudioEventClassifier()
        // Continuous loud audio for 40s then quiet. Without the flush fix this returns 0 events,
        // with it, the 30s raw-buffer cap forces a flush, then the quiet hangover emits a second.
        val types = feedBuffers(c, 44) { i -> if (i < 40) loudBuffer() else quietBuffer() }
        assertTrue("expected >=2 flushed events, got ${types.size}", types.size >= 2)
    }

    @Test
    fun continuousLoudUnder30s_withoutQuiet_emitsNothingYet() {
        val c = AudioEventClassifier()
        // 20s of continuous loud audio, never dropping, never reaching the 30s flush cap.
        val types = feedBuffers(c, 20) { loudBuffer() }
        // The event is still open (held in the buffer, waiting for quiet or the 30s flush).
        assertTrue(types.isEmpty())
    }

    @Test
    fun sustainedLoudAudio_flushEventsAreLoudEnoughToPersist() {
        val c = AudioEventClassifier()
        var emitted = false
        for (i in 0 until 41) {
            val buf = if (i < 40) loudBuffer() else quietBuffer()
            val res = c.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)
            if (res != null && res.first.intensityDecibels > 50) emitted = true
        }
        assertTrue(emitted)
    }

    @Test
    fun `zcr heuristic classifies short cough burst inside 1s production buffer as COUGH`() {
        val c = AudioEventClassifier()
        // 300ms low-frequency burst inside a 1s buffer (production AudioCollector buffer size)
        val coughBuffer = ShortArray(sampleRate) { i ->
            if (i < (sampleRate * 0.3).toInt()) {
                (sin(2 * PI * 300.0 * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
            } else {
                0
            }
        }
        val types = feedBuffers(c, 5) { i -> if (i == 0) coughBuffer else quietBuffer() }
        assertEquals(listOf(AudioEventType.COUGH), types)
    }

    @Test
    fun `zcr heuristic keeps multi-second low-zcr event as SNORE`() {
        val c = AudioEventClassifier()
        val snoreBuffer = ShortArray(sampleRate) { i ->
            (sin(2 * PI * 150.0 * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
        }
        val types = feedBuffers(c, 6) { i -> if (i < 2) snoreBuffer else quietBuffer() }
        assertEquals(listOf(AudioEventType.SNORE), types)
    }

    private fun coughShapedBuffer(): ShortArray = ShortArray(sampleRate) { i ->
        if (i < (sampleRate * 0.3).toInt()) {
            (sin(2 * PI * 300.0 * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
        } else {
            0
        }
    }

    private fun feedCoughShapedBurst(classifier: AudioEventClassifier) =
        feedBuffers(classifier, 5) { i -> if (i == 0) coughShapedBuffer() else quietBuffer() }

    @Test
    fun `yamnet silence at low confidence never falls through to cough or snore`() {
        // F-3 regression: the audited night relabeled 113 YAMNet "Silence" rows
        // (mean confidence 0.17) as COUGH via the ZCR fallback.
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = null, confidence = 0.15f, snoreProbability = 0f, rawLabel = "Silence"
                )
            }
        )
        val types = feedCoughShapedBurst(classifier)
        assertEquals(listOf(AudioEventType.AMBIENT), types)
    }

    @Test
    fun `yamnet silence event is excluded from stats`() {
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = null, confidence = 0.15f, snoreProbability = 0f, rawLabel = "Silence"
                )
            }
        )
        var excluded: Boolean? = null
        for (i in 0 until 5) {
            val buf = if (i == 0) coughShapedBuffer() else quietBuffer()
            classifier.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                excluded = it.first.excludedFromStats
            }
        }
        assertEquals(true, excluded)
    }

    @Test
    fun `low confidence mapped yamnet arousal type is gated to ambient`() {
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.COUGH, confidence = 0.15f,
                    snoreProbability = 0f, rawLabel = "Cough"
                )
            }
        )
        assertEquals(listOf(AudioEventType.AMBIENT), feedCoughShapedBurst(classifier))
    }

    @Test
    fun `confident mapped yamnet type is kept`() {
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.COUGH, confidence = 0.9f,
                    snoreProbability = 0f, rawLabel = "Cough"
                )
            }
        )
        assertEquals(listOf(AudioEventType.COUGH), feedCoughShapedBurst(classifier))
    }

    @Test
    fun `heuristic only mode without yamnet still classifies the same burst`() {
        val classifier = AudioEventClassifier()
        assertEquals(listOf(AudioEventType.COUGH), feedCoughShapedBurst(classifier))
    }

    private fun toneWithAmp(freqHz: Double, amp: Double): ShortArray = ShortArray(sampleRate) { i ->
        (sin(2 * PI * freqHz * i / sampleRate) * amp * Short.MAX_VALUE).toInt().toShort()
    }

    @Test
    fun `steady fan noise produces zero false events after adaptive floor warms up`() {
        val c = AudioEventClassifier()
        // ~55 dB steady fan (RMS ≈ 560 => amp ≈ 0.024).
        val fan = toneWithAmp(120.0, 0.024)
        var eventsAfterWarmup = 0
        for (sec in 0 until 60) {
            val res = c.processBuffer(fan, sessionId = 1, timestampMillis = sec * 1000L)
            if (sec >= 20 && res != null) eventsAfterWarmup++
        }
        assertEquals("expected zero events over steady fan after warm-up", 0, eventsAfterWarmup)
    }

    @Test
    fun `snore burst rising fifteen dB above steady fan still detects as SNORE`() {
        val c = AudioEventClassifier()
        val fan = toneWithAmp(120.0, 0.024) // ~55 dB
        val snoreOnFan = toneWithAmp(150.0, 0.16) // ~71 dB (+16 dB over fan)
        val emitted = mutableListOf<AudioEventType>()
        for (sec in 0 until 30) {
            val buf = if (sec in 20..22) snoreOnFan else fan
            c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                if (sec >= 20) emitted += it.first.type
            }
        }
        assertEquals(listOf(AudioEventType.SNORE), emitted)
    }

    @Test
    fun `mic sensitivity offset shifts adaptive detection threshold`() {
        val fan = toneWithAmp(120.0, 0.024) // ~55 dB
        val mildBurst = toneWithAmp(150.0, 0.08) // ~65 dB (+10 dB over fan)

        val sensitive = AudioEventClassifier(sensitivityOffsetDb = 6f)
        val strict = AudioEventClassifier(sensitivityOffsetDb = -6f)
        val sensitiveEvents = mutableListOf<AudioEventType>()
        val strictEvents = mutableListOf<AudioEventType>()

        for (sec in 0 until 30) {
            val buf = if (sec in 20..21) mildBurst else fan
            sensitive.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                if (sec >= 20) sensitiveEvents += it.first.type
            }
            strict.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                if (sec >= 20) strictEvents += it.first.type
            }
        }

        assertEquals(1, sensitiveEvents.size)
        assertEquals(0, strictEvents.size)
    }

    @Test
    fun `yamnet DEVICE_NOISE blocks ZCR fallback from reclassifying as SNORE and persists metadata`() {
        val c = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.DEVICE_NOISE,
                    confidence = 0.87f,
                    snoreProbability = 0.04f,
                    rawLabel = "Mechanical fan"
                )
            }
        )
        val lowZcrBurst = toneWithAmp(150.0, 0.5)
        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (i in 0 until 6) {
            val buf = if (i < 2) lowZcrBurst else quietBuffer()
            c.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                emitted += it.first
            }
        }
        assertEquals(1, emitted.size)
        val event = emitted.single()
        assertEquals(AudioEventType.DEVICE_NOISE, event.type)
        assertEquals(0.87f, event.confidence!!, 0.0001f)
        assertEquals(0.04f, event.snoreProbability!!, 0.0001f)
        assertEquals("Mechanical fan", event.rawLabel)
    }
}
