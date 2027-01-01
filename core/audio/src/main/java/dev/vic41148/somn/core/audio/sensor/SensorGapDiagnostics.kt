package dev.vic41148.somn.core.audio.sensor

import kotlin.math.max

/**
 * Snapshot of overnight accelerometer delivery gaps (v0.2.9 Item 1.4).
 * Histograms are aligned across 6 fixed buckets:
 * `<150ms`, `150-500ms`, `500-2000ms`, `2-10s`, `10-35s`, `>35s`.
 */
data class SensorGapDiagnosticsSnapshot(
    val sampleCount: Long,
    val sensorGapBuckets: List<Long>,
    val wallGapBuckets: List<Long>,
    val maxSensorGapMs: Double,
    val maxWallGapMs: Long,
    val screenOffSamples: Long,
    val dozeSamples: Long
) {
    fun toDiagnosticFields(): Map<String, Any?> = mapOf(
        "sample_count" to sampleCount,
        "bucket_labels" to SensorGapDiagnosticsTracker.BUCKET_LABELS,
        "sensor_gap_buckets" to sensorGapBuckets,
        "wall_gap_buckets" to wallGapBuckets,
        "max_sensor_gap_ms" to maxSensorGapMs,
        "max_wall_gap_ms" to maxWallGapMs,
        "screen_off_samples" to screenOffSamples,
        "doze_samples" to dozeSamples
    )
}

/**
 * Pure JVM-testable tracker comparing `SensorEvent.timestamp` (elapsedRealtimeNanos)
 * deltas against wall-clock arrival deltas alongside screen-off / Doze state.
 */
class SensorGapDiagnosticsTracker {

    companion object {
        val BUCKET_LABELS = listOf("<150ms", "150-500ms", "500-2000ms", "2-10s", "10-35s", ">35s")

        internal fun bucketIndex(deltaMs: Double): Int = when {
            deltaMs < 150.0 -> 0
            deltaMs < 500.0 -> 1
            deltaMs < 2_000.0 -> 2
            deltaMs < 10_000.0 -> 3
            deltaMs < 35_000.0 -> 4
            else -> 5
        }
    }

    private val sensorBuckets = LongArray(6)
    private val wallBuckets = LongArray(6)
    private var lastSensorTimestampNs: Long? = null
    private var lastWallMillis: Long? = null
    private var maxSensorGapMs = 0.0
    private var maxWallGapMs = 0L
    private var sampleCount = 0L
    private var screenOffSamples = 0L
    private var dozeSamples = 0L

    @Synchronized
    fun reset() {
        sensorBuckets.fill(0L)
        wallBuckets.fill(0L)
        lastSensorTimestampNs = null
        lastWallMillis = null
        maxSensorGapMs = 0.0
        maxWallGapMs = 0L
        sampleCount = 0L
        screenOffSamples = 0L
        dozeSamples = 0L
    }

    @Synchronized
    fun record(
        sensorTimestampNs: Long,
        wallMillis: Long,
        isScreenOff: Boolean,
        isDoze: Boolean
    ) {
        sampleCount++
        if (isScreenOff) screenOffSamples++
        if (isDoze) dozeSamples++

        lastSensorTimestampNs?.let { prevNs ->
            val deltaMs = (sensorTimestampNs - prevNs) / 1_000_000.0
            if (deltaMs >= 0.0) {
                sensorBuckets[bucketIndex(deltaMs)]++
                maxSensorGapMs = max(maxSensorGapMs, deltaMs)
            }
        }
        lastWallMillis?.let { prevWall ->
            val deltaMs = wallMillis - prevWall
            if (deltaMs >= 0L) {
                wallBuckets[bucketIndex(deltaMs.toDouble())]++
                maxWallGapMs = max(maxWallGapMs, deltaMs)
            }
        }
        lastSensorTimestampNs = sensorTimestampNs
        lastWallMillis = wallMillis
    }

    @Synchronized
    fun snapshotAndReset(): SensorGapDiagnosticsSnapshot {
        val snap = SensorGapDiagnosticsSnapshot(
            sampleCount = sampleCount,
            sensorGapBuckets = sensorBuckets.toList(),
            wallGapBuckets = wallBuckets.toList(),
            maxSensorGapMs = maxSensorGapMs,
            maxWallGapMs = maxWallGapMs,
            screenOffSamples = screenOffSamples,
            dozeSamples = dozeSamples
        )
        reset()
        return snap
    }
}
