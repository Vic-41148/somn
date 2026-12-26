package dev.vic41148.somn.core.audio.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class VectorMovementTrackerTest {

    @Test
    fun `pure 15 degree rotation at constant gravity is captured while scalar deviation stays near zero`() {
        val scalar = GravityBaseline()
        val vector = VectorMovementTracker()
        val g = 9.81f
        var t = 0L

        // Seed and settle upright along +Z for 6s at 10 Hz.
        repeat(60) {
            scalar.sample(g, t)
            vector.sample(0f, 0f, g, t)
            t += 100_000_000L
        }
        val settled = vector.consumeEpochFeatures()!!
        assertEquals(0f, settled.vecRms, 0.001f)
        assertEquals(0f, settled.deltaThetaMaxDeg, 0.001f)
        assertEquals(VectorMovementTracker.FEATURE_VERSION_SHADOW_V1, settled.featureVersion)

        // Rotate instantaneously by 15 degrees keeping |a| == 9.81 exactly.
        val rad = 15.0 * PI / 180.0
        val rx = (g * sin(rad)).toFloat()
        val rz = (g * cos(rad)).toFloat()
        val rotatedNorm = sqrt((rx * rx + rz * rz).toDouble()).toFloat()
        val scalarDev = scalar.sample(rotatedNorm, t)
        vector.sample(rx, 0f, rz, t)

        val rotated = vector.consumeEpochFeatures()
        assertNotNull(rotated)
        assertTrue("expected scalar deviation ~0, got $scalarDev", scalarDev < 0.01f)
        assertEquals(15f, rotated!!.deltaThetaMaxDeg, 0.5f)
        assertTrue("expected nonzero vecRms, got ${rotated.vecRms}", rotated.vecRms > 1.0f)
    }

    @Test
    fun `steady rest reports near zero features and consume resets without dropping baseline`() {
        val vector = VectorMovementTracker()
        assertNull(vector.consumeEpochFeatures())

        var t = 0L
        repeat(20) {
            vector.sample(0f, 0f, 9.81f, t)
            t += 100_000_000L
        }
        val first = vector.consumeEpochFeatures()!!
        assertEquals(0f, first.vecRms, 0.001f)
        assertEquals(0f, first.deltaThetaMaxDeg, 0.001f)
        assertNull(vector.consumeEpochFeatures())

        // Baseline persists across consume calls.
        vector.sample(0f, 9.81f, 0f, t)
        val after = vector.consumeEpochFeatures()!!
        assertEquals(90f, after.deltaThetaMaxDeg, 0.5f)
    }
}
