package dev.vic41148.somn.feature.tracking.service

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Master audio-clip opt-in: with `saveAudioClips` off no event type may persist
 * a WAV clip (the service then inserts the row with a null clipPath, so no file
 * is written); with it on, only TALK/ANOMALY still need their own opt-in.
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
