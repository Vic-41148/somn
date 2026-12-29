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
        // F-8: warmup epochs report null until the gravity EMA settles.
        assertNull(vector.consumeEpochFeatures())
        // Jump past the warmup window, still at rest.
        vector.sample(0f, 0f, g, t)
        t += (VectorMovementTracker.WARMUP_MS + 1_000L) * 1_000_000L
        vector.sample(0f, 0f, g, t)
        val settled = vector.consumeEpochFeatures()!!
        assertEquals(0f, settled.vecRms, 0.001f)
        assertEquals(0f, settled.deltaThetaMaxDeg, 0.001f)
        assertEquals(VectorMovementTracker.FEATURE_VERSION_SHADOW_V2, settled.featureVersion)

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
        // F-8: inside the warmup window features are suppressed, not reported.
        assertNull(vector.consumeEpochFeatures())

        // Past warmup, steady rest reports near-zero features.
        t += VectorMovementTracker.WARMUP_MS * 1_000_000L
        vector.sample(0f, 0f, 9.81f, t)
        val first = vector.consumeEpochFeatures()!!
        assertEquals(0f, first.vecRms, 0.001f)
        assertEquals(0f, first.deltaThetaMaxDeg, 0.001f)
        assertNull(vector.consumeEpochFeatures())

        // Baseline persists across consume calls.
        vector.sample(0f, 9.81f, 0f, t)
        val after = vector.consumeEpochFeatures()!!
        assertEquals(90f, after.deltaThetaMaxDeg, 0.5f)
    }

    @Test
    fun `warmup decay does not leak into the first reported epoch`() {
        val vector = VectorMovementTracker()
        var t = 0L
        // Phone put down tilted, then settles upright: early residuals are decay.
        repeat(10) {
            vector.sample(9.81f, 0f, 0f, t)
            t += 100_000_000L
        }
        val warmupFeatures = vector.consumeEpochFeatures()
        assertNull(warmupFeatures)

        // After warmup at rest along the settled axis: near zero, not decay.
        t += VectorMovementTracker.WARMUP_MS * 1_000_000L
        vector.sample(9.81f, 0f, 0f, t)
        val settled = vector.consumeEpochFeatures()!!
        assertEquals(0f, settled.vecRms, 0.001f)
        assertEquals(0f, settled.deltaThetaMaxDeg, 0.001f)
    }

    @Test
    fun `permanent mattress tilt settles within the same epoch without multi-minute smear`() {
        val vector = VectorMovementTracker()
        val g = 9.81f
        val dtNs = 100_000_000L // 10 Hz
        var t = 0L

        // Warm up upright past WARMUP_MS (30s) and consume the settled baseline epoch.
        repeat(400) {
            vector.sample(0f, 0f, g, t)
            t += dtNs
        }
        val baseline = vector.consumeEpochFeatures()!!
        assertEquals(0f, baseline.vecRms, 0.001f)
        assertEquals(VectorMovementTracker.FEATURE_VERSION_SHADOW_V2, baseline.featureVersion)

        // 30s turn epoch: 10s upright, then permanently tilted 5.34 deg (|a| = 9.81) for 20s.
        val rad = 5.34 * PI / 180.0
        val rx = (g * sin(rad)).toFloat()
        val rz = (g * cos(rad)).toFloat()
        repeat(100) {
            vector.sample(0f, 0f, g, t)
            t += dtNs
        }
        repeat(200) {
            vector.sample(rx, 0f, rz, t)
            t += dtNs
        }
        val turnEpoch = vector.consumeEpochFeatures()!!
        assertTrue("expected deltaThetaMaxDeg >= 4.5, got ${turnEpoch.deltaThetaMaxDeg}", turnEpoch.deltaThetaMaxDeg >= 4.5f)
        assertTrue("expected vecRms > 0.10, got ${turnEpoch.vecRms}", turnEpoch.vecRms > 0.10f)
        assertEquals(VectorMovementTracker.FEATURE_VERSION_SHADOW_V2, turnEpoch.featureVersion)

        // E+1: immediately still at new 5.34 deg tilt — no 6-minute decay tail.
        repeat(300) {
            vector.sample(rx, 0f, rz, t)
            t += dtNs
        }
        val e1 = vector.consumeEpochFeatures()!!
        assertTrue("expected E+1 vecRms < 0.005, got ${e1.vecRms}", e1.vecRms < 0.005f)
        assertTrue("expected E+1 deltaThetaMaxDeg < 0.05, got ${e1.deltaThetaMaxDeg}", e1.deltaThetaMaxDeg < 0.05f)

        // E+2 and E+3 stay firmly at noise floor.
        repeat(2) { idx ->
            repeat(300) {
                vector.sample(rx, 0f, rz, t)
                t += dtNs
            }
            val still = vector.consumeEpochFeatures()!!
            assertTrue("expected E+${idx + 2} vecRms < 0.001, got ${still.vecRms}", still.vecRms < 0.001f)
            assertTrue("expected E+${idx + 2} deltaThetaMaxDeg < 0.01, got ${still.deltaThetaMaxDeg}", still.deltaThetaMaxDeg < 0.01f)
        }
    }

    @Test
    fun `boundary tilt near end of epoch clears completely by second still epoch`() {
        val vector = VectorMovementTracker()
        val g = 9.81f
        val dtNs = 100_000_000L // 10 Hz
        var t = 0L

        // Warm up upright past WARMUP_MS.
        repeat(400) {
            vector.sample(0f, 0f, g, t)
            t += dtNs
        }
        vector.consumeEpochFeatures()

        // 30s epoch: upright for 29s, permanent 5.34 deg tilt during final 1s (10 samples).
        val rad = 5.34 * PI / 180.0
        val rx = (g * sin(rad)).toFloat()
        val rz = (g * cos(rad)).toFloat()
        repeat(290) {
            vector.sample(0f, 0f, g, t)
            t += dtNs
        }
        repeat(10) {
            vector.sample(rx, 0f, rz, t)
            t += dtNs
        }
        val turnEpoch = vector.consumeEpochFeatures()!!
        assertTrue("expected deltaThetaMaxDeg >= 4.5, got ${turnEpoch.deltaThetaMaxDeg}", turnEpoch.deltaThetaMaxDeg >= 4.5f)

        // E+1 finishes settling; E+2 must be completely clear.
        repeat(300) {
            vector.sample(rx, 0f, rz, t)
            t += dtNs
        }
        vector.consumeEpochFeatures()

        repeat(300) {
            vector.sample(rx, 0f, rz, t)
            t += dtNs
        }
        val e2 = vector.consumeEpochFeatures()!!
        assertTrue("expected E+2 vecRms < 0.001, got ${e2.vecRms}", e2.vecRms < 0.001f)
        assertTrue("expected E+2 deltaThetaMaxDeg < 0.01, got ${e2.deltaThetaMaxDeg}", e2.deltaThetaMaxDeg < 0.01f)
    }
}
