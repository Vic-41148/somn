package dev.vic41148.somn.feature.tracking.service

import dev.vic41148.somn.core.domain.model.SONAR_FEATURE_ENABLED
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
    fun `sonar with microphone permission stays sonar only while feature enabled`() {
        // F-30: while SONAR_FEATURE_ENABLED is false the effective mode is forced
        // to accelerometer at every entry point; no secret sonar runs.
        assertEquals(
            if (SONAR_FEATURE_ENABLED) TrackingMode.SONAR else TrackingMode.ACCELEROMETER,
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
