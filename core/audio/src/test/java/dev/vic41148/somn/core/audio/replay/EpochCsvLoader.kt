package dev.vic41148.somn.core.audio.replay

import java.io.InputStream

/** One recorded accelerometer epoch, as exported for offline replay (3.8/F13). */
data class EpochRow(
    val timestampMillis: Long,
    val movementMagnitude: Float,
    val movementVariability: Float
)

/**
 * Header-driven loader for epoch CSVs with `timestampMillis`,
 * `movementMagnitude`, and `movementVariability` columns (any order, extra
 * columns ignored). Blank lines are skipped; malformed rows fail loudly with
 * their line number so a broken fixture can never silently replay as fewer
 * epochs than intended. Pure Kotlin, no Android imports.
 */
object EpochCsvLoader {

    fun parse(text: String): List<EpochRow> {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        require(lines.isNotEmpty()) { "Epoch CSV is empty" }
        val header = lines.first().split(',').map { it.trim().lowercase() }
        val timestampColumn = column(header, "timestampmillis")
        val magnitudeColumn = column(header, "movementmagnitude")
        val variabilityColumn = column(header, "movementvariability")

        return lines.drop(1).mapIndexed { index, line ->
            val lineNumber = index + 2
            val cells = line.split(',')
            require(cells.size > maxOf(timestampColumn, magnitudeColumn, variabilityColumn)) {
                "Epoch CSV line $lineNumber has ${cells.size} columns: $line"
            }
            EpochRow(
                timestampMillis = cells[timestampColumn].trim().toLongOrNull()
                    ?: throw IllegalArgumentException(
                        "Epoch CSV line $lineNumber: bad timestampMillis '${cells[timestampColumn]}'"
                    ),
                movementMagnitude = cells[magnitudeColumn].trim().toFloatOrNull()
                    ?: throw IllegalArgumentException(
                        "Epoch CSV line $lineNumber: bad movementMagnitude '${cells[magnitudeColumn]}'"
                    ),
                movementVariability = cells[variabilityColumn].trim().toFloatOrNull()
                    ?: throw IllegalArgumentException(
                        "Epoch CSV line $lineNumber: bad movementVariability '${cells[variabilityColumn]}'"
                    )
            )
        }
    }

    fun parse(input: InputStream): List<EpochRow> = parse(input.readBytes().toString(Charsets.UTF_8))

    private fun column(header: List<String>, name: String): Int {
        val index = header.indexOf(name)
        require(index >= 0) { "Epoch CSV header is missing '$name': $header" }
        return index
    }
}
