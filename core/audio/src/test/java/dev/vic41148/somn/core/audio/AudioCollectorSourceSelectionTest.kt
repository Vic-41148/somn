package dev.vic41148.somn.core.audio

import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioCollectorSourceSelectionTest {

    @Test
    fun `selectAudioSourceCandidates prefers UNPROCESSED then VOICE_RECOGNITION then MIC when supported`() {
        val candidates = selectAudioSourceCandidates(supportsUnprocessed = true)
        assertEquals(
            listOf(
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            ),
            candidates
        )
        assertEquals("UNPROCESSED", audioSourceName(MediaRecorder.AudioSource.UNPROCESSED))
    }

    @Test
    fun `selectAudioSourceCandidates skips UNPROCESSED when unsupported`() {
        val candidates = selectAudioSourceCandidates(supportsUnprocessed = false)
        assertEquals(
            listOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            ),
            candidates
        )
        assertEquals("VOICE_RECOGNITION", audioSourceName(MediaRecorder.AudioSource.VOICE_RECOGNITION))
        assertEquals("MIC", audioSourceName(MediaRecorder.AudioSource.MIC))
    }

    @Test
    fun `tryDisableAudioEffect distinguishes unavailable, disabled, refused, and exception`() {
        val unavailable = tryDisableAudioEffect(
            isAvailable = { false },
            disable = { error("must not be called") }
        )
        assertEquals(EffectDisableOutcome(available = false, disabled = false), unavailable)

        val disabled = tryDisableAudioEffect(
            isAvailable = { true },
            disable = { true }
        )
        assertEquals(EffectDisableOutcome(available = true, disabled = true), disabled)

        val refused = tryDisableAudioEffect(
            isAvailable = { true },
            disable = { false }
        )
        assertEquals(EffectDisableOutcome(available = true, disabled = false), refused)

        val failed = tryDisableAudioEffect(
            isAvailable = { error("HAL error") },
            disable = { true }
        )
        assertEquals(EffectDisableOutcome(available = false, disabled = false), failed)

        val meta = AudioCaptureMetadata(
            audioSourceName = "VOICE_RECOGNITION",
            audioSourceId = MediaRecorder.AudioSource.VOICE_RECOGNITION,
            usedFallback = false,
            agcDisabled = refused.disabled,
            nsDisabled = disabled.disabled,
            agcAvailable = refused.available,
            nsAvailable = disabled.available
        )
        assertEquals(true, meta.agcAvailable)
        assertEquals(false, meta.agcDisabled)
        assertEquals(true, meta.nsAvailable)
        assertEquals(true, meta.nsDisabled)
    }
}
