package dev.vic41148.somn.core.audio.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 3.8: epoch CSVs load by header name and fail loudly on malformed rows. */
class EpochCsvLoaderTest {

    @Test
    fun parsesColumnsInHeaderOrder() {
        val rows = EpochCsvLoader.parse(
            """
            timestampMillis,movementMagnitude,movementVariability
            0,0.02,0.01
            30000,0.30,0.20
            """.trimIndent()
        )

        assertEquals(2, rows.size)
        assertEquals(EpochRow(0L, 0.02f, 0.01f), rows[0])
        assertEquals(EpochRow(30_000L, 0.30f, 0.20f), rows[1])
    }

    @Test
    fun parsesReorderedColumnsAndSkipsBlankLines() {
        val rows = EpochCsvLoader.parse(
            """
            movementVariability,timestampMillis,movementMagnitude

            0.01,0,0.02

            """.trimIndent()
        )

        assertEquals(listOf(EpochRow(0L, 0.02f, 0.01f)), rows)
    }

    @Test
    fun rejectsMissingColumn() {
        assertThrows(IllegalArgumentException::class.java) {
            EpochCsvLoader.parse("timestampMillis,movementMagnitude\n0,0.02")
        }
    }

    @Test
    fun rejectsMalformedNumberWithLineNumber() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            EpochCsvLoader.parse(
                "timestampMillis,movementMagnitude,movementVariability\n0,wobbly,0.01"
            )
        }
        assertEquals(
            true,
            error.message?.contains("line 2") == true
        )
    }
}
