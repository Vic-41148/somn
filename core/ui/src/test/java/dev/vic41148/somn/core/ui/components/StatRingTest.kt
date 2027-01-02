package dev.vic41148.somn.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatRingTest {

    @Test
    fun `ring value scale is untouched at normal font scale`() {
        assertEquals(1f, statRingValueScale(1f), 0.0001f)
        assertEquals(1f, statRingValueScale(0.85f), 0.0001f)
    }

    @Test
    fun `ring value scale cancels large font scales so text stays inside the ring`() {
        // F-13: at 1.3x font scale the value (e.g. "6h 40m") overlapped the stroke.
        // Shrinking by 1/fontScale^2 leaves headroom after the system multiplies
        // fontScale back in, so the value fits instead of ellipsizing/overlapping.
        assertEquals(1f / (1.3f * 1.3f), statRingValueScale(1.3f), 0.0001f)
        // Effective on-screen size after the system multiplies fontScale back in:
        val effective = statRingValueScale(1.3f) * 1.3f
        assertTrue("effective size must stay below the base size", effective < 0.85f)
    }

    @Test
    fun `ring value scale never shrinks below the legibility floor`() {
        assertEquals(0.5f, statRingValueScale(3f), 0.0001f)
    }
}
