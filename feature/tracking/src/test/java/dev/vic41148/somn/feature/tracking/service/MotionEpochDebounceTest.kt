package dev.vic41148.somn.feature.tracking.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks in the significant-motion insert debounce: sustained shaking fires a motion event
 * per sensor sample, but only the first per epoch window may insert an epoch row. The
 * regular 30s epoch for the covered window is always kept (P5) so its real movement
 * and vector features reach storage and the calibration CSV.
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

    @Test
    fun `lift inserts are suppressed during the placement minute`() {
        val trackingStart = 1_000_000L
        // Placement burst: the audited night inserted 10 rows into the first 34s.
        assertFalse(liftEpochInsertDue(0L, trackingStart + 5_000L, trackingStart))
        assertFalse(liftEpochInsertDue(0L, trackingStart + 34_000L, trackingStart))
        assertFalse(
            liftEpochInsertDue(
                0L,
                trackingStart + SleepTrackingService.LIFT_PLACEMENT_QUIET_MS - 1,
                trackingStart
            )
        )
    }

    @Test
    fun `lift insert is due after placement quiet and debounce`() {
        val trackingStart = 1_000_000L
        val dueAt = trackingStart + SleepTrackingService.LIFT_PLACEMENT_QUIET_MS
        assertTrue(liftEpochInsertDue(0L, dueAt, trackingStart))
        // A second lift inside the debounce window is not due.
        assertFalse(liftEpochInsertDue(dueAt, dueAt + 10_000L, trackingStart))
        assertTrue(
            liftEpochInsertDue(
                dueAt,
                dueAt + SleepTrackingService.MOTION_EPOCH_DEBOUNCE_MS,
                trackingStart
            )
        )
    }

    @Test
    fun `two lift epochs never share a timestamp`() {
        val trackingStart = 1_000_000L
        val insertAt = trackingStart + 120_000L
        assertFalse(liftEpochInsertDue(insertAt, insertAt, trackingStart))
    }
}
