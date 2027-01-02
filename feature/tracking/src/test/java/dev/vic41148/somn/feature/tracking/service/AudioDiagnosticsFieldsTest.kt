package dev.vic41148.somn.feature.tracking.service

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AudioDiagnosticsFieldsTest {

    @Test
    fun audioEventFieldsIncludeSpeechScoreAndNeverLeakClipPath() {
        val event = AudioEvent(
            id = 12L,
            sessionId = 3L,
            timestampMillis = 1_798_759_493_973L,
            durationSeconds = 30,
            type = AudioEventType.SNORE,
            intensityDecibels = 48,
            clipPath = "/data/user/0/dev.vic41148.somn/files/sleep_snore/secret.wav.enc",
            rawLabel = "Snoring",
            confidence = 0.9961f,
            snoreProbability = 0.9961f,
            maxSpeechFamilyProbability = 0.4141f,
            hasSpeechVeto = false,
            yamnetInferenceFailed = false
        )

        val fields = buildAudioEventDiagnosticFields(
            event = event,
            clipSaved = true,
            excludedFromStats = false
        )

        assertEquals(1_798_759_493_973L, fields["event_ts_ms"])
        assertEquals("SNORE", fields["type"])
        assertEquals(30, fields["duration_s"])
        assertEquals(48, fields["intensity_db"])
        assertEquals("Snoring", fields["raw_label"])
        assertEquals(0.9961f, fields["confidence"])
        assertEquals(0.9961f, fields["snore_probability"])
        assertEquals(0.4141f, fields["max_speech_prob"])
        assertEquals(false, fields["speech_veto"])
        assertEquals(false, fields["yamnet_failed"])
        assertEquals(true, fields["clip_saved"])
        assertEquals(false, fields["excluded_from_stats"])
        assertFalse(fields.containsKey("clip_path"))
        assertFalse(fields.values.any { it?.toString()?.contains("secret.wav") == true })
    }

    @Test
    fun audioEventFieldsPreserveNullScoresForFallbackEvents() {
        val event = AudioEvent(
            sessionId = 1L,
            timestampMillis = 1000L,
            durationSeconds = 2,
            type = AudioEventType.AMBIENT,
            intensityDecibels = 40
        )
        val fields = buildAudioEventDiagnosticFields(
            event = event,
            clipSaved = false,
            excludedFromStats = true
        )
        assertNull(fields["raw_label"])
        assertNull(fields["confidence"])
        assertNull(fields["snore_probability"])
        assertNull(fields["max_speech_prob"])
        assertEquals(false, fields["clip_saved"])
        assertEquals(true, fields["excluded_from_stats"])
    }

    @Test
    fun audioSummaryAlwaysEmitsExplicitZeroVetoAndFailureCounters() {
        val fields = buildAudioSummaryDiagnosticFields(
            audioSource = "VOICE_RECOGNITION",
            audioDropsTotal = 0,
            audioResetsTotal = 0,
            yamnetEnabled = true,
            yamnetDroppedWindows = 0,
            rejectedCounts = mapOf("motion_spike" to 3)
        )

        assertEquals(true, fields["yamnet_enabled"])
        assertEquals(0, fields["yamnet_speech_veto_count"])
        assertEquals(0, fields["yamnet_inference_failed_count"])
        assertEquals(mapOf("motion_spike" to 3), fields["rejected_counts"])
    }
}
