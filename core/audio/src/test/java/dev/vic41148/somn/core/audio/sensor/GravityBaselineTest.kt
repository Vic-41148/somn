package dev.vic41148.somn.core.audio.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GravityBaselineTest {

    private fun feed(
        baseline: GravityBaseline,
        magnitude: Float,
        fromNanos: Long,
        samples: Int,
        stepNanos: Long = 100_000_000L // 100ms, the collector's requested rate
    ): Float {
        var deviation = 0f
        for (i in 0 until samples) {
            deviation = baseline.sample(magnitude, fromNanos + i * stepNanos)
        }
        return deviation
    }

    @Test
    fun `resting sensor offset settles to near-zero deviation`() {
        // A sensor reading a steady 10.35 at rest (0.54 above nominal gravity): against a
        // fixed 9.81 reference every epoch would classify AWAKE (threshold 0.15). Against
        // its own baseline the deviation must collapse to noise level.
        val baseline = GravityBaseline()
        val twentySecondsNanos = 20L * 1_000_000_000L
        val settled = feed(baseline, magnitude = 10.35f, fromNanos = 0L, samples = 200)
        // 200 samples * 100ms = 20s: past the initial window, EMA holding the offset.
        assertTrue("settled deviation was $settled", settled < 0.02f)
        assertEquals(10.35f, baseline.value, 0.02f)
        @Suppress("UNUSED_EXPRESSION")
        twentySecondsNanos
    }

    @Test
    fun `genuine movement still registers large deviation after settling`() {
        val baseline = GravityBaseline()
        feed(baseline, magnitude = 10.35f, fromNanos = 0L, samples = 200)

        // Norm oscillation as during shaking (gravity-dominated but swinging hard).
        var maxDeviation = 0f
        var t = 200L * 100_000_000L
        repeat(50) { i ->
            val magnitude = if (i % 2 == 0) 13.5f else 7.0f
            maxDeviation = maxOf(maxDeviation, baseline.sample(magnitude, t))
            t += 100_000_000L
        }
        assertTrue("movement deviation was $maxDeviation", maxDeviation > 1.5f)
    }

    @Test
    fun `implausible zero samples do not seed the baseline`() {
        // Emulator/virtual sensors can emit 0,0,0 before the first real reading. Seeding
        // from that would make real gravity (~9.81) look like violent movement.
        val baseline = GravityBaseline()
        repeat(20) { i ->
            assertEquals(0f, baseline.sample(0f, i * 100_000_000L), 0f)
        }
        // First plausible sample seeds; steady gravity then reads near-zero deviation.
        val settled = feed(baseline, magnitude = 9.81f, fromNanos = 2_000_000_000L, samples = 100)
        assertTrue("settled deviation was $settled", settled < 0.02f)
    }

    @Test
    fun `startup ramp samples do not seed the baseline`() {
        // Virtual sensors can ramp through mid-range magnitudes (e.g. 6.0) before real
        // gravity arrives; seeding there makes settled gravity look like movement.
        val baseline = GravityBaseline()
        repeat(30) { i ->
            assertEquals(0f, baseline.sample(6.0f, i * 100_000_000L), 0f)
        }
        val settled = feed(baseline, magnitude = 9.81f, fromNanos = 3_000_000_000L, samples = 100)
        assertTrue("settled deviation was $settled", settled < 0.02f)
    }

    @Test
    fun `slow drift is tracked without large deviation`() {
        val baseline = GravityBaseline()
        var deviation = 0f
        val steps = 6_000 // 10 minutes at 100ms
        for (i in 0 until steps) {
            // Magnitude drifts 9.81 -> 10.61 linearly over 10 minutes.
            val magnitude = 9.81f + 0.8f * i / steps
            deviation = baseline.sample(magnitude, i * 100_000_000L)
        }
        assertTrue("drift deviation was $deviation", deviation < 0.2f)
    }
}
