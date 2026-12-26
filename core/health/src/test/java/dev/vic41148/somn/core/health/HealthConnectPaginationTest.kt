package dev.vic41148.somn.core.health

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthConnectPaginationTest {

    @Test
    fun collectAllPages_accumulatesAcrossPageTokensAndTerminatesOnRepeatOrNull() = runBlocking {
        val tokensSeen = mutableListOf<String?>()
        val pages = mapOf(
            null to (listOf("a", "b") to "p2"),
            "p2" to (listOf("c") to "p3"),
            "p3" to (listOf("d", "e") to null)
        )

        val collected = collectAllPages { token ->
            tokensSeen += token
            pages.getValue(token)
        }

        assertEquals(listOf(null, "p2", "p3"), tokensSeen)
        assertEquals(listOf("a", "b", "c", "d", "e"), collected)
    }

    @Test
    fun collectAllPages_breaksOnDuplicatePageTokenCycle() = runBlocking {
        val collected = collectAllPages { token ->
            when (token) {
                null -> listOf(1) to "loop"
                else -> listOf(2) to "loop"
            }
        }
        assertEquals(listOf(1, 2), collected)
    }
}
