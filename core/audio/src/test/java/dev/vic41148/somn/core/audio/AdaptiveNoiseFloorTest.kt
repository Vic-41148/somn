package dev.vic41148.somn.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveNoiseFloorTest {

    @Test
    fun `warmup requires sixty samples before reporting ready`() {
        val floor = AdaptiveNoiseFloor()
        repeat(59) { floor.push(200f) }
        assertFalse(floor.isReady)

        floor.push(200f)
        assertTrue(floor.isReady)
        assertEquals(200f, floor.currentFloorRms, 0.1f)
    }

    @Test
    fun `floor freezes while episode is open and clamps to base range`() {
        val floor = AdaptiveNoiseFloor()
        repeat(60) { floor.push(400f) }
        val base = floor.currentFloorRms

        // Frozen episode pushes must not pull the baseline up.
        repeat(200) { floor.push(10_000f, frozen = true) }
        assertEquals(base, floor.currentFloorRms, 0.1f)

        // Unfrozen extreme loud/quiet inputs clamp to [base/4, base*2].
        repeat(450) { floor.push(20_000f, frozen = false) }
        assertEquals(base * 2f, floor.currentFloorRms, 1f)

        repeat(450) { floor.push(10f, frozen = false) }
        assertEquals(base / 4f, floor.currentFloorRms, 1f)
    }

    @Test
    fun `snoreIntensityScale maps peak dB over floor into one to five`() {
        assertEquals(1, AdaptiveNoiseFloor.snoreIntensityScale(13.0))
        assertEquals(2, AdaptiveNoiseFloor.snoreIntensityScale(17.0))
        assertEquals(3, AdaptiveNoiseFloor.snoreIntensityScale(22.0))
        assertEquals(4, AdaptiveNoiseFloor.snoreIntensityScale(27.0))
        assertEquals(5, AdaptiveNoiseFloor.snoreIntensityScale(35.0))
    }
}
