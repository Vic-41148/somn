package dev.vic41148.somn.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-B4: a freshly generated recovery key must not become the active passphrase
 * until the user confirms they saved it. Dismissing the show-once dialog (stray
 * tap, Back) abandons the pending key and leaves the stored key untouched; saving
 * to file or tapping "I saved it" activates exactly that key, exactly once.
 */
class PendingRecoveryKeyTest {

    @Test
    fun abandonLeavesNothingToActivate() {
        val pending = PendingRecoveryKey()
        pending.offer("NEW-KEY")
        pending.abandon()

        assertFalse(pending.hasPending)
        assertNull(pending.takeForActivation())
    }

    @Test
    fun activationReturnsTheOfferedKeyOnce() {
        val pending = PendingRecoveryKey()
        pending.offer("NEW-KEY")

        assertTrue(pending.hasPending)
        assertEquals("NEW-KEY", pending.peek())
        assertEquals("NEW-KEY", pending.takeForActivation())
        assertFalse(pending.hasPending)
        assertNull(pending.takeForActivation())
    }

    @Test
    fun offeringAgainReplacesTheUnconfirmedKey() {
        val pending = PendingRecoveryKey()
        pending.offer("FIRST")
        pending.offer("SECOND")

        assertEquals("SECOND", pending.takeForActivation())
    }

    @Test
    fun activateWithNothingPendingIsNull() {
        assertNull(PendingRecoveryKey().takeForActivation())
    }

    @Test
    fun offerDoesNotActivate() {
        // F-B4 regression: showing a generated key must not make it active. The old
        // behaviour persisted on generation, so a stray dismiss stranded backups
        // behind a key nobody held.
        val pending = PendingRecoveryKey()
        pending.offer("NEW-KEY")

        assertNull(pending.activeKey)
        assertEquals("NEW-KEY", pending.peek())
    }

    @Test
    fun confirmActivationActivatesOnlyTheOfferedKey() {
        val pending = PendingRecoveryKey()
        pending.offer("NEW-KEY")

        assertEquals("NEW-KEY", pending.confirmActivation())
        assertEquals("NEW-KEY", pending.activeKey)
        assertFalse(pending.hasPending)
    }

    @Test
    fun abandonKeepsPreviouslyActiveKey() {
        val pending = PendingRecoveryKey()
        pending.offer("FIRST")
        pending.confirmActivation()
        pending.offer("SECOND")
        pending.abandon()

        assertEquals("FIRST", pending.activeKey)
        assertNull(pending.takeForActivation())
    }
}
