package dev.vic41148.somn.feature.tracking

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Locks in the incomplete-session recovery decision: a surviving alarm-ended marker for
 * the active session means a full finalize even when the session is also stale; a stale
 * session without a marker recovers as partial; a fresh session without a marker is left
 * alone (tracking may genuinely be in progress in another process state).
 */
class IncompleteFinalizeModeTest {

    @Test
    fun `alarm marker for the active session finalizes fully even when stale`() {
        assertEquals(
            IncompleteFinalizeMode.FULL_ALARM_ENDED,
            incompleteFinalizeMode(markerSessionId = 7L, activeSessionId = 7L, isStale = true)
        )
        assertEquals(
            IncompleteFinalizeMode.FULL_ALARM_ENDED,
            incompleteFinalizeMode(markerSessionId = 7L, activeSessionId = 7L, isStale = false)
        )
    }

    @Test
    fun `stale session without matching marker recovers as partial`() {
        assertEquals(
            IncompleteFinalizeMode.PARTIAL_STALE,
            incompleteFinalizeMode(markerSessionId = null, activeSessionId = 7L, isStale = true)
        )
        assertEquals(
            IncompleteFinalizeMode.PARTIAL_STALE,
            incompleteFinalizeMode(markerSessionId = 3L, activeSessionId = 7L, isStale = true)
        )
    }

    @Test
    fun `fresh session without marker is left alone`() {
        assertEquals(
            IncompleteFinalizeMode.NONE,
            incompleteFinalizeMode(markerSessionId = null, activeSessionId = 7L, isStale = false)
        )
        assertEquals(
            IncompleteFinalizeMode.NONE,
            incompleteFinalizeMode(markerSessionId = 3L, activeSessionId = 7L, isStale = false)
        )
    }
}
