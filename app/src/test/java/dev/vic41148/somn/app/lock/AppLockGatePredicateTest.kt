package dev.vic41148.somn.app.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-H5: gated content — including the update restore prompt, which now composes
 * inside [AppLockGate] — must stay hidden while the lock is on and the user has
 * not unlocked, and open immediately when the lock is off, already unlocked, or
 * there is no activity to authenticate against.
 */
class AppLockGatePredicateTest {

    @Test
    fun lockedGateKeepsContentHidden() {
        assertFalse(
            appLockInitiallyOpen(lockEnabled = true, unlocked = false, hasActivity = true)
        )
    }

    @Test
    fun gateOpensWhenLockOffUnlockedOrNoActivity() {
        assertTrue(
            appLockInitiallyOpen(lockEnabled = false, unlocked = false, hasActivity = true)
        )
        assertTrue(
            appLockInitiallyOpen(lockEnabled = true, unlocked = true, hasActivity = true)
        )
        assertTrue(
            appLockInitiallyOpen(lockEnabled = true, unlocked = false, hasActivity = false)
        )
    }
}
