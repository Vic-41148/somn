package dev.vic41148.somn.feature.tracking.service

import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Verifies [foregroundServiceTypeMask], the Android 14+ foreground-service type mask built from
 * the runtime permissions actually held. These constants are compile-time values, so a plain JVM
 * unit test can assert them without a device.
 */
class ForegroundServiceTypeMaskTest {

    @Test
    fun `mic granted claims microphone type`() {
        val mask = foregroundServiceTypeMask(recordAudioGranted = true)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, mask)
        assertFalse(
            "mic mask must not include health type",
            mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH != 0
        )
    }

    @Test
    fun `no mic falls back to specialUse`() {
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            foregroundServiceTypeMask(recordAudioGranted = false)
        )
    }
}
