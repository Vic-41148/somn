package dev.vic41148.somn.feature.tracking.service

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Master audio-clip opt-in: with `saveAudioClips` off no event type may persist
 * a WAV clip (the service then inserts the row with a null clipPath, so no file
 * is written); with it on, only TALK/ANOMALY still need their own opt-in. The
 * direct YAMNet speech veto and fail-closed inference failure additionally
 * suppress non-talk clips while talk clips are off and YAMNet is active.
 */
class AudioClipPersistenceGateTest {

    @Test
    fun `master opt-in off blocks every event type regardless of the talk sub-gate`() {
        AudioEventType.entries.forEach { type ->
            assertFalse(
                "expected no clip for $type",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = false,
                    recordTalkAnomalyClips = false
                )
            )
            assertFalse(
                "expected no clip for $type even with the talk sub-gate on",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = false,
                    recordTalkAnomalyClips = true
                )
            )
        }
    }

    @Test
    fun `master opt-in on allows non-sensitive event types without the talk sub-gate`() {
        listOf(
            AudioEventType.SNORE,
            AudioEventType.COUGH,
            AudioEventType.AMBIENT,
            AudioEventType.SNEEZE,
            AudioEventType.BREATHING,
            AudioEventType.MOVEMENT,
            AudioEventType.DEVICE_NOISE
        ).forEach { type ->
            assertTrue(
                "expected clip allowed for $type",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = true,
                    recordTalkAnomalyClips = false
                )
            )
        }
    }

    @Test
    fun `speech veto suppresses non-talk clips when yamnet is active and talk clips are off`() {
        listOf(
            AudioEventType.SNORE,
            AudioEventType.COUGH,
            AudioEventType.AMBIENT,
            AudioEventType.SNEEZE,
            AudioEventType.BREATHING,
            AudioEventType.MOVEMENT,
            AudioEventType.DEVICE_NOISE
        ).forEach { type ->
            assertFalse(
                "expected speech veto to block clip for $type",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = true,
                    recordTalkAnomalyClips = false,
                    hasSpeechVeto = true,
                    yamnetInferenceFailed = false,
                    yamnetActive = true
                )
            )
        }
    }

    @Test
    fun `failed yamnet inference suppresses non-talk clips fail-closed when talk clips are off`() {
        listOf(AudioEventType.SNORE, AudioEventType.COUGH, AudioEventType.AMBIENT).forEach { type ->
            assertFalse(
                "expected failed inference to block clip for $type",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = true,
                    recordTalkAnomalyClips = false,
                    hasSpeechVeto = false,
                    yamnetInferenceFailed = true,
                    yamnetActive = true
                )
            )
        }
    }

    @Test
    fun `speech veto and failed inference do not suppress clips when yamnet is inactive`() {
        assertTrue(
            shouldPersistAudioClip(
                type = AudioEventType.SNORE,
                saveAudioClips = true,
                recordTalkAnomalyClips = false,
                hasSpeechVeto = true,
                yamnetInferenceFailed = true,
                yamnetActive = false
            )
        )
    }

    @Test
    fun `explicit talk clip opt-in overrides the speech veto and the failed inference gate`() {
        assertTrue(
            shouldPersistAudioClip(
                type = AudioEventType.SNORE,
                saveAudioClips = true,
                recordTalkAnomalyClips = true,
                hasSpeechVeto = true,
                yamnetInferenceFailed = true,
                yamnetActive = true
            )
        )
        assertTrue(
            shouldPersistAudioClip(
                type = AudioEventType.TALK,
                saveAudioClips = true,
                recordTalkAnomalyClips = true,
                hasSpeechVeto = true,
                yamnetInferenceFailed = false,
                yamnetActive = true
            )
        )
    }

    @Test
    fun `clean yamnet event without speech passes the clip gate`() {
        assertTrue(
            shouldPersistAudioClip(
                type = AudioEventType.SNORE,
                saveAudioClips = true,
                recordTalkAnomalyClips = false,
                hasSpeechVeto = false,
                yamnetInferenceFailed = false,
                yamnetActive = true
            )
        )
    }

    @Test
    fun `talk and anomaly still require the talk sub-gate when the master opt-in is on`() {
        listOf(AudioEventType.TALK, AudioEventType.ANOMALY).forEach { type ->
            assertFalse(
                "expected no clip for $type without the talk sub-gate",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = true,
                    recordTalkAnomalyClips = false
                )
            )
            assertTrue(
                "expected clip allowed for $type with the talk sub-gate",
                shouldPersistAudioClip(
                    type = type,
                    saveAudioClips = true,
                    recordTalkAnomalyClips = true
                )
            )
        }
    }
}
