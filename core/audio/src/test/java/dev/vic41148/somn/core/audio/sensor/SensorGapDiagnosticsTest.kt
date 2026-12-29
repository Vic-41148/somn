package dev.vic41148.somn.core.audio.sensor

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorGapDiagnosticsTest {

    @Test
    fun `tracker buckets sensor and wall deltas and counts screen-off and doze samples`() {
        val tracker = SensorGapDiagnosticsTracker()
        tracker.record(sensorTimestampNs = 1_000_000_000L, wallMillis = 10_000L, isScreenOff = false, isDoze = false)
        tracker.record(sensorTimestampNs = 1_100_000_000L, wallMillis = 10_100L, isScreenOff = true, isDoze = false)  // 100ms -> b0
        tracker.record(sensorTimestampNs = 1_400_000_000L, wallMillis = 12_500L, isScreenOff = true, isDoze = true)   // 300ms -> b1, 2400ms -> b3
        tracker.record(sensorTimestampNs = 41_400_000_000L, wallMillis = 52_500L, isScreenOff = true, isDoze = true)  // 40s -> b5

        val snap = tracker.snapshotAndReset()
        assertEquals(4L, snap.sampleCount)
        assertEquals(listOf(1L, 1L, 0L, 0L, 0L, 1L), snap.sensorGapBuckets)
        assertEquals(listOf(1L, 0L, 0L, 1L, 0L, 1L), snap.wallGapBuckets)
        assertEquals(40_000.0, snap.maxSensorGapMs, 0.01)
        assertEquals(40_000L, snap.maxWallGapMs)
        assertEquals(3L, snap.screenOffSamples)
        assertEquals(2L, snap.dozeSamples)

        val afterReset = tracker.snapshotAndReset()
        assertEquals(0L, afterReset.sampleCount)
    }
}
