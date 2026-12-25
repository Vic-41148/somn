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

    private fun mainActivitySource(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(
                dir,
                "app/src/main/java/dev/vic41148/somn/app/MainActivity.kt"
            )
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        fail("MainActivity.kt not found walking up from ${System.getProperty("user.dir")}")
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
}
