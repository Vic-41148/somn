package dev.vic41148.somn.feature.tracking.service

import dev.vic41148.somn.core.domain.model.TrackingMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Locks in the sonar permission fallback in [effectiveTrackingMode]: sonar needs the
 * microphone, so without RECORD_AUDIO the session must run on the accelerometer instead
 * of starting a recorder that can only read silence.
 */
class EffectiveTrackingModeTest {

    @Test
    fun `sonar without microphone permission falls back to accelerometer`() {
        assertEquals(
            TrackingMode.ACCELEROMETER,
            effectiveTrackingMode(TrackingMode.SONAR, recordAudioGranted = false)
        )
    }

    @Test
    fun `sonar with microphone permission stays sonar`() {
        assertEquals(
            TrackingMode.SONAR,
            effectiveTrackingMode(TrackingMode.SONAR, recordAudioGranted = true)
        )
    }

    @Test
    fun `accelerometer is never changed by permission state`() {
        assertEquals(
            TrackingMode.ACCELEROMETER,
            effectiveTrackingMode(TrackingMode.ACCELEROMETER, recordAudioGranted = false)
        )
        assertEquals(
            TrackingMode.ACCELEROMETER,
            effectiveTrackingMode(TrackingMode.ACCELEROMETER, recordAudioGranted = true)
        )
    }
}
