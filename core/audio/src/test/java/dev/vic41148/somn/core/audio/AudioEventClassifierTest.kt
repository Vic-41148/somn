package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // Mandatory v0.2.9 regression test #6: pins v0.2.7 audio gate constants & excludedFromStats.
    @Test
    fun `v027 audio gate constants and low-confidence YAMNet AMBIENT exclusion stay pinned`() {
        assertEquals(0.30f, AudioEventClassifier.MIN_YAMNET_CONFIDENCE, 0.0f)
        assertEquals(13.0, AudioEventClassifier.ADAPTIVE_MARGIN_DB, 0.0)
        assertEquals(36.0, AudioEventClassifier.MIN_SILENT_ROOM_DB, 0.0)

        val rejected = mutableListOf<String>()
        val c = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.COUGH,
                    confidence = 0.17f, // below 0.30f floor
                    snoreProbability = 0.02f,
                    rawLabel = "Cough"
                )
            },
            onRejectedEvent = { reason, _, _, _, _ -> rejected += reason }
        )
        val burst = toneWithAmp(150.0, 0.5)
        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (i in 0 until 6) {
            val buf = if (i < 2) burst else quietBuffer()
            c.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                emitted += it.first
            }
        }
        assertEquals(1, emitted.size)
        assertEquals(AudioEventType.AMBIENT, emitted.single().type)
        assertTrue(emitted.single().excludedFromStats)
        assertEquals(listOf("yamnet_low_conf"), rejected)
    }

    @Test
    fun `resetStreamingState drops open episode buffer without discarding ambient floor`() {
        val fan = toneWithAmp(120.0, 0.024) // ~55 dB
        val loud = toneWithAmp(150.0, 0.5)
        val floor = AdaptiveNoiseFloor()
        val c = AudioEventClassifier(noiseFloor = floor)
        for (sec in 0 until 20) {
            c.processBuffer(fan, sessionId = 1, timestampMillis = sec * 1000L)
        }
        assertTrue(floor.isReady)
        // Start an episode then simulate a capture drop -> resetStreamingState().
        c.processBuffer(loud, sessionId = 1, timestampMillis = 20_000L)
        c.resetStreamingState()
        assertTrue("Ambient floor must remain ready across streaming reset", floor.isReady)
        // Subsequent quiet buffers must NOT emit the aborted episode.
        for (sec in 21 until 27) {
            assertEquals(null, c.processBuffer(quietBuffer(), sessionId = 1, timestampMillis = sec * 1000L))
        }
    }

    @Test
    fun `below-floor burst fires rejected callback instead of emitting`() {
        val rejected = mutableListOf<String>()
        val c = AudioEventClassifier(
            onRejectedEvent = { reason, _, _, _, _ -> rejected += reason }
        )
        val whisper = toneWithAmp(180.0, 0.01) // ~47 dB > 45 dB open, < 50 dB fallback emit
        for (sec in 0 until 6) {
            val buf = if (sec < 2) whisper else quietBuffer()
            assertEquals(null, c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L))
        }
        assertTrue("Expected below_floor rejection, got $rejected", "below_floor" in rejected)
    }

    // Item 1.6 (#112) replay baseline check: periodic 1s snores with 5s quiet gaps split
    // into 4 events under QUIET_BUFFERS_TO_CLOSE=4, while keeping a distinct talk/cough
    // burst 6s later strictly separate (longer close delay would over-merge unrelated events).
    @Test
    fun `snore close-delay replay baseline separates distinct talk burst after 6s gap`() {
        val snore = toneWithAmp(150.0, 0.5)
        val talk = toneWithAmp(1800.0, 0.5)
        val c = AudioEventClassifier()
        val emitted = mutableListOf<AudioEventType>()
        // 1s snore, 5s quiet (4 buffers close it at sec=5), then 1s talk at sec=6, 4s quiet.
        for (sec in 0 until 14) {
            val buf = when (sec) {
                0 -> snore
                7 -> talk
                else -> quietBuffer()
            }
            c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                emitted += it.first.type
            }
        }
        assertEquals(listOf(AudioEventType.SNORE, AudioEventType.TALK), emitted)
    }

    @Test
    fun `lastBufferWasLoud tracks live loudness and clears on close or reset`() {
        val loud = toneWithAmp(150.0, 0.5)
        val c = AudioEventClassifier()
        // Loud buffer 1 & 2: episode is open, processBuffer still returns null, lastBufferWasLoud is true.
        assertEquals(null, c.processBuffer(loud, sessionId = 1, timestampMillis = 0L))
        assertTrue(c.lastBufferWasLoud)
        assertTrue(c.isInOpenEpisode)
        assertEquals(null, c.processBuffer(loud, sessionId = 1, timestampMillis = 1000L))
        assertTrue(c.lastBufferWasLoud)

        // Quiet buffers 1..3: still open, but current buffer is quiet so lastBufferWasLoud is false.
        for (sec in 2..4) {
            assertEquals(null, c.processBuffer(quietBuffer(), sessionId = 1, timestampMillis = sec * 1000L))
            assertFalse(c.lastBufferWasLoud)
            assertTrue(c.isInOpenEpisode)
        }
        // Quiet buffer 4 closes and emits the event, while lastBufferWasLoud stays false.
        val emitted = c.processBuffer(quietBuffer(), sessionId = 1, timestampMillis = 5000L)
        assertTrue(emitted != null)
        assertFalse(c.lastBufferWasLoud)
        assertFalse(c.isInOpenEpisode)

        // Loud followed by resetStreamingState clears both flags.
        c.processBuffer(loud, sessionId = 1, timestampMillis = 6000L)
        assertTrue(c.lastBufferWasLoud)
        c.resetStreamingState()
        assertFalse(c.lastBufferWasLoud)
        assertFalse(c.isInOpenEpisode)
    }

    @Test
    fun `brief soft room transient after warmup is gated to AMBIENT instead of COUGH`() {
        val rejected = mutableListOf<String>()
        val floor = AdaptiveNoiseFloor()
        val c = AudioEventClassifier(
            noiseFloor = floor,
            onRejectedEvent = { reason, _, _, _, _ -> rejected += reason }
        )
        val roomTone = toneWithAmp(120.0, 0.002) // ~33 dB
        for (sec in 0 until 20) {
            c.processBuffer(roomTone, sessionId = 1, timestampMillis = sec * 1000L)
        }
        assertTrue(floor.isReady)

        // 300ms low-ZCR burst at ~55 dB (1s RMS ~50 dB, +17 dB over floor, < 60 dB cough gate).
        val softTransient = ShortArray(sampleRate) { i ->
            if (i < (sampleRate * 0.3).toInt()) {
                (sin(2 * PI * 300.0 * i / sampleRate) * 0.025 * Short.MAX_VALUE).toInt().toShort()
            } else {
                0
            }
        }
        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (sec in 20 until 26) {
            val buf = if (sec == 20) softTransient else roomTone
            c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                emitted += it.first
            }
        }
        assertEquals(1, emitted.size)
        assertEquals(AudioEventType.AMBIENT, emitted.single().type)
        assertTrue(emitted.single().excludedFromStats)
        assertTrue("Expected zcr_ambiguous_transient rejection, got $rejected", "zcr_ambiguous_transient" in rejected)
    }

    @Test
    fun `ultra-brief low-zcr bump without yamnet is gated to AMBIENT instead of COUGH`() {
        val c = AudioEventClassifier()
        val bump = ShortArray(sampleRate) { i ->
            if (i < (sampleRate * 0.1).toInt()) {
                (sin(2 * PI * 150.0 * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
            } else {
                0
            }
        }
        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (i in 0 until 6) {
            val buf = if (i == 0) bump else quietBuffer()
            c.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                emitted += it.first
            }
        }
        assertEquals(1, emitted.size)
        assertEquals(AudioEventType.AMBIENT, emitted.single().type)
        assertTrue(emitted.single().excludedFromStats)
    }

    @Test
    fun `genuine loud cough burst after warmup still classifies as COUGH`() {
        val floor = AdaptiveNoiseFloor()
        val c = AudioEventClassifier(noiseFloor = floor)
        val roomTone = toneWithAmp(120.0, 0.002) // ~33 dB
        for (sec in 0 until 20) {
            c.processBuffer(roomTone, sessionId = 1, timestampMillis = sec * 1000L)
        }
        assertTrue(floor.isReady)

        val cough = ShortArray(sampleRate) { i ->
            if (i < (sampleRate * 0.3).toInt()) {
                (sin(2 * PI * 300.0 * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
            } else {
                0
            }
        }
        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (sec in 20 until 26) {
            val buf = if (sec == 20) cough else roomTone
            c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                emitted += it.first
            }
        }
        assertEquals(1, emitted.size)
        assertEquals(AudioEventType.COUGH, emitted.single().type)
        assertFalse(emitted.single().excludedFromStats)
    }

    @Test
    fun `active duration uses adaptive threshold so soft sustained snore stays SNORE`() {
        val floor = AdaptiveNoiseFloor()
        val c = AudioEventClassifier(noiseFloor = floor)
        val quietFloor = toneWithAmp(120.0, 0.001) // ~27 dB
        for (sec in 0 until 20) {
            c.processBuffer(quietFloor, sessionId = 1, timestampMillis = sec * 1000L)
        }
        assertTrue(floor.isReady)

        // 0.3s at ~53 dB + 0.7s at ~42 dB: hardcoded 45 dB sees only 0.3s (transient/cough window),
        // while adaptive floor (27 + 13 = 40 dB) sees all 1.0s active -> SNORE.
        val softSnore = ShortArray(sampleRate) { i ->
            val amp = if (i < (sampleRate * 0.3).toInt()) 0.02 else 0.006
            (sin(2 * PI * 150.0 * i / sampleRate) * amp * Short.MAX_VALUE).toInt().toShort()
        }
        val emitted = mutableListOf<AudioEventType>()
        for (sec in 20 until 26) {
            val buf = if (sec == 20) softSnore else quietFloor
            c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                emitted += it.first.type
            }
        }
        assertEquals(listOf(AudioEventType.SNORE), emitted)
    }

    @Test
    fun `high-zcr speech burst after warmup without yamnet still classifies as TALK`() {
        val floor = AdaptiveNoiseFloor()
        val c = AudioEventClassifier(noiseFloor = floor)
        val roomTone = toneWithAmp(120.0, 0.002)
        for (sec in 0 until 20) {
            c.processBuffer(roomTone, sessionId = 1, timestampMillis = sec * 1000L)
        }
        val talk = toneWithAmp(1800.0, 0.3)
        val emitted = mutableListOf<AudioEventType>()
        for (sec in 20 until 26) {
            val buf = if (sec == 20) talk else roomTone
            c.processBuffer(buf, sessionId = 1, timestampMillis = sec * 1000L)?.let {
                emitted += it.first.type
            }
        }
        assertEquals(listOf(AudioEventType.TALK), emitted)
    }

    private fun emitSingleEvent(
        classifier: AudioEventClassifier
    ): dev.vic41148.somn.core.domain.model.AudioEvent {
        val burst = toneWithAmp(150.0, 0.5)
        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (i in 0 until 6) {
            val buf = if (i < 2) burst else quietBuffer()
            classifier.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                emitted += it.first
            }
        }
        assertEquals(1, emitted.size)
        return emitted.single()
    }

    @Test
    fun `speech burst inside a snore event sets hasSpeechVeto without changing the snore label`() {
        // The detailed result stands in for the aggregate over every window: snore
        // wins the top label, but one speech-heavy window pushed the max
        // speech-family probability over the veto threshold.
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.SNORE,
                    confidence = 0.9f,
                    snoreProbability = 0.9f,
                    rawLabel = "Snoring",
                    maxSpeechFamilyProbability = 0.95f
                )
            }
        )

        val event = emitSingleEvent(classifier)

        assertEquals(AudioEventType.SNORE, event.type)
        assertEquals(0.95f, event.maxSpeechFamilyProbability!!, 0.0001f)
        assertTrue(event.hasSpeechVeto)
        assertFalse(event.yamnetInferenceFailed)
    }

    @Test
    fun `speech veto boundary is inclusive at the threshold`() {
        fun classifierFor(speechProbability: Float) = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.SNORE,
                    confidence = 0.9f,
                    snoreProbability = 0.9f,
                    rawLabel = "Snoring",
                    maxSpeechFamilyProbability = speechProbability
                )
            }
        )

        assertTrue(
            emitSingleEvent(classifierFor(AudioEventClassifier.SPEECH_VETO_THRESHOLD)).hasSpeechVeto
        )
        assertFalse(emitSingleEvent(classifierFor(0.69f)).hasSpeechVeto)
    }

    @Test
    fun `yamnet returning null fails closed without changing the fallback label`() {
        val classifier = AudioEventClassifier(yamnetClassifyDetailed = { null })

        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (i in 0 until 5) {
            val buf = if (i == 0) coughShapedBuffer() else quietBuffer()
            classifier.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                emitted += it.first
            }
        }

        assertEquals(1, emitted.size)
        val event = emitted.single()
        assertEquals(AudioEventType.COUGH, event.type)
        assertEquals(null, event.maxSpeechFamilyProbability)
        assertFalse(event.hasSpeechVeto)
        assertTrue(event.yamnetInferenceFailed)
    }

    @Test
    fun `yamnet throwing fails closed instead of propagating out of processBuffer`() {
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = { throw IllegalStateException("model died") }
        )

        val event = emitSingleEvent(classifier)

        assertEquals(AudioEventType.SNORE, event.type)
        assertTrue(event.yamnetInferenceFailed)
        assertFalse(event.hasSpeechVeto)
    }

    @Test
    fun `partial yamnet window failure on the result fails closed`() {
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = {
                YamnetInferenceResult(
                    type = AudioEventType.SNORE,
                    confidence = 0.9f,
                    snoreProbability = 0.9f,
                    rawLabel = "Snoring",
                    maxSpeechFamilyProbability = 0.1f,
                    inferenceFailed = true
                )
            }
        )

        val event = emitSingleEvent(classifier)

        assertEquals(AudioEventType.SNORE, event.type)
        assertTrue(event.yamnetInferenceFailed)
    }

    @Test
    fun `heuristic only mode is neither a speech veto nor an inference failure`() {
        val classifier = AudioEventClassifier()

        val emitted = mutableListOf<dev.vic41148.somn.core.domain.model.AudioEvent>()
        for (i in 0 until 5) {
            val buf = if (i == 0) coughShapedBuffer() else quietBuffer()
            classifier.processBuffer(buf, sessionId = 1, timestampMillis = i * 1000L)?.let {
                emitted += it.first
            }
        }

        val event = emitted.single()
        assertEquals(AudioEventType.COUGH, event.type)
        assertFalse(event.hasSpeechVeto)
        assertFalse(event.yamnetInferenceFailed)
        assertEquals(null, event.maxSpeechFamilyProbability)
    }

    @Test
    fun `high-zcr talk event does not poison subsequent low-zcr snore event`() {
        val c = AudioEventClassifier()
        val highZcrTalk = toneWithAmp(2500.0, 0.5) // 5000 zero crossings/sec -> TALK
        val lowZcrSnore = toneWithAmp(150.0, 0.5)  // 300 zero crossings/sec -> SNORE
        val emitted = mutableListOf<AudioEventType>()

        var ts = 0L
        // Emit TALK event (2 loud buffers + quiet tail past close delay).
        repeat(2) {
            c.processBuffer(highZcrTalk, sessionId = 1, timestampMillis = ts)?.let { emitted += it.first.type }
            ts += 1000L
        }
        repeat(6) {
            c.processBuffer(quietBuffer(), sessionId = 1, timestampMillis = ts)?.let { emitted += it.first.type }
            ts += 1000L
        }
        // Emit SNORE event (2 loud buffers + quiet tail).
        repeat(2) {
            c.processBuffer(lowZcrSnore, sessionId = 1, timestampMillis = ts)?.let { emitted += it.first.type }
            ts += 1000L
        }
        repeat(6) {
            c.processBuffer(quietBuffer(), sessionId = 1, timestampMillis = ts)?.let { emitted += it.first.type }
            ts += 1000L
        }

        assertEquals(listOf(AudioEventType.TALK, AudioEventType.SNORE), emitted)
    }
}
