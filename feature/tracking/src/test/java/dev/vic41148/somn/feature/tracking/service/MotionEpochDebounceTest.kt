package dev.vic41148.somn.feature.tracking.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks in the significant-motion insert debounce: sustained shaking fires a motion event
 * per sensor sample, but only the first per epoch window may insert an epoch row (and arm
 * the skip that suppresses the regular epoch carrying the smart-wake check).
 */
class MotionEpochDebounceTest {

    @Test
    fun `first motion event after a quiet period is due`() {
        assertTrue(motionEpochDue(lastInsertMillis = 0L, nowMillis = 100_000L))
    }

    @Test
    fun `motion events inside the debounce window are not due`() {
        val last = 100_000L
        assertFalse(motionEpochDue(last, last + 1_000L))
        assertFalse(motionEpochDue(last, last + SleepTrackingService.MOTION_EPOCH_DEBOUNCE_MS - 1))
    }

    @Test
    fun `motion event at the debounce boundary is due again`() {
        val last = 100_000L
        assertTrue(motionEpochDue(last, last + SleepTrackingService.MOTION_EPOCH_DEBOUNCE_MS))
    }
}
