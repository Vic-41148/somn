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
}
