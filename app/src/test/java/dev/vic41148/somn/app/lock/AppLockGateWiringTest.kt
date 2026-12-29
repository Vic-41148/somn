package dev.vic41148.somn.app.lock

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * RV-M6 wiring cover for F-H5: the update restore prompt must compose INSIDE
 * [AppLockGate]'s content lambda in MainActivity. Moving it back outside the
 * gate (the original bug) fails this test — the predicate test alone cannot
 * see the composition site.
 */
class AppLockGateWiringTest {

    private fun mainActivitySource(): String = sourceUnder(
        "app/src/main/java/dev/vic41148/somn/app/MainActivity.kt"
    )

    private fun sourceUnder(relativePath: String): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        fail("$relativePath not found walking up from ${System.getProperty("user.dir")}")
        error("unreachable")
    }

    private fun matchingClose(source: String, openIndex: Int, open: Char, close: Char): Int {
        var depth = 0
        for (i in openIndex until source.length) {
            when (source[i]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        fail("unbalanced '$open' from index $openIndex")
        error("unreachable")
    }

    @Test
    fun restorePromptComposesInsideAppLockGate() {
        val source = mainActivitySource()
        val gateCall = source.indexOf("AppLockGate(")
        assertTrue("AppLockGate call not found", gateCall >= 0)
        val callOpen = gateCall + "AppLockGate".length
        val callClose = matchingClose(source, callOpen, '(', ')')
        val lambdaOpen = source.indexOf('{', callClose)
        assertTrue("AppLockGate content lambda not found", lambdaOpen >= 0)
        val lambdaClose = matchingClose(source, lambdaOpen, '{', '}')

        val promptAt = source.indexOf(".RestorePrompt()")
        assertTrue("RestorePrompt invocation not found", promptAt >= 0)
        assertTrue(
            "RestorePrompt must compose inside AppLockGate content (found at $promptAt, " +
                "gate lambda spans $lambdaOpen..$lambdaClose)",
            promptAt in (lambdaOpen + 1) until lambdaClose
        )
    }

    /**
     * E1: the locked/PIN-entry surface must be FLAG_SECURE. There is no PIN
     * entry field anywhere in feature/settings (standalone and store only
     * toggle the lock after a canAuthenticate check): the actual credential
     * entry is the system prompt launched from AppLockGate's LOCKED path, so
     * SecureScreen belongs there. It must sit after the state `when` (every
     * non-locked state returns inside it), and SecureScreen's DisposableEffect
     * must clear the flag on dispose so normal content is not left secured.
     */
    @Test
    fun lockedScreenIsSecureAndFlagClearsOnDispose() {
        val gate = sourceUnder(
            "app/src/main/java/dev/vic41148/somn/app/lock/AppLockGate.kt"
        )
        val secureAt = gate.indexOf("SecureScreen(enabled = true)")
        assertTrue("AppLockGate must secure the locked screen", secureAt >= 0)
        val lockedBranchAt = gate.indexOf("AppLockState.LOCKED -> Unit")
        assertTrue("locked branch not found", lockedBranchAt >= 0)
        assertTrue(
            "SecureScreen must only run on the locked path (after the state when)",
            secureAt > lockedBranchAt
        )
        val promptAt = gate.indexOf("BiometricPrompt(", secureAt)
        assertTrue("credential prompt must be created after securing", promptAt > secureAt)

        val secureScreen = sourceUnder(
            "core/ui/src/main/java/dev/vic41148/somn/core/ui/components/SecureScreen.kt"
        )
        assertTrue(
            "SecureScreen must clear FLAG_SECURE on dispose so the flag cannot leak",
            secureScreen.contains("onDispose") &&
                secureScreen.contains("clearFlags(WindowManager.LayoutParams.FLAG_SECURE)")
        )
    }
}
