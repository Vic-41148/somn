package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.ImportResult
import dev.vic41148.somn.core.domain.model.ImportWarning
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import java.io.BufferedReader
import java.io.IOException
import java.io.StringReader
import java.text.ParseException
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/**
 * DATA-02: parses a Sleep as Android `sleep-export.csv` file into Somn [SleepSession]s.
 *
 * Sleep as Android's export format is **not officially documented by Urbandroid**, this parser
 * targets the column layout used by widely-circulated community reverse-engineering write-ups
 * (`Id`, `Tz`, `From`, `To`, `Sched`, `Hours`, `Rating`, `Comment`, `Framerate`, `Snore`, `Noise`,
 * `Cycles`, `DeepSleep`, `LenAdjust`, `Geo`) and is deliberately defensive: columns are matched
 * by header name (case-insensitive) rather than fixed position. It ignores unknown/extra columns.
 * It skips and counts any row it cannot confidently map to a real sleep session rather than guess at it. Only `From`/`To` are load-bearing, a row without both is
 * unimportable and is skipped. Everything else (rating, comment, deep-sleep%, timezone, hours) is
 * a best-effort enrichment. This is explicitly a lossy, best-effort import, not a full-fidelity
 * round-trip, Sleep as Android has no equivalent for cycle-phase/pregnancy/ADHD/ASD context,
 * per-epoch sleep stages, or audio events, so none of that transfers. Imported sessions are
 * marked in [SleepSession.notes] ("Imported from Sleep as Android: ...") rather than via
 * [SleepSession.isPartial], that flag has a distinct, narrower meaning elsewhere (REL-02: a
 * tracking session cut short by the service dying mid-night), and reusing it here would make
 * imported nights trigger that "incomplete night" UI/logic for the wrong reason.
 */
class ImportSleepAsAndroidUseCase {

    operator fun invoke(csv: String): ImportResult =
        invoke(BufferedReader(StringReader(csv)))

    operator fun invoke(reader: BufferedReader): ImportResult {
        // Strip an optional single leading UTF-8 BOM without loading the whole file.
        reader.mark(1)
        val firstCh = reader.read()
        if (firstCh == -1) {
            return ImportResult(emptyList(), 0, listOf(ImportWarning.EmptyFile))
        }
        if (firstCh != '\uFEFF'.code) {
            reader.reset()
        }

        // Detect delimiter from the first non-blank physical line.
        var firstPhysicalLine: String? = null
        while (true) {
            val line = readBoundedPhysicalLine(reader, MAX_RECORD_CHARS) ?: break
            if (line.isNotBlank()) {
                firstPhysicalLine = line
                break
            }
        }
        if (firstPhysicalLine == null) {
            return ImportResult(emptyList(), 0, listOf(ImportWarning.EmptyFile))
        }

        val delimiter = if (firstPhysicalLine.count { it == ';' } >= firstPhysicalLine.count { it == ',' }) ';' else ','
        val recordReader = StreamingCsvRecordReader(firstPhysicalLine + "\n", reader, delimiter)

        val rawHeader = recordReader.nextRecord(maxRetainedColumns = -1)
            ?: return ImportResult(emptyList(), 0, listOf(ImportWarning.EmptyFile))

        val header = rawHeader.map { it.trim().lowercase(Locale.US) }
        val headerFirstCell = header.firstOrNull()

        val fromIndex = header.indexOfFirst { it == "from" }
        val toIndex = header.indexOfFirst { it == "to" }
        val ratingIndex = header.indexOfFirst { it == "rating" }
        val commentIndex = header.indexOfFirst { it == "comment" }
        val deepSleepIndex = header.indexOfFirst { it == "deepsleep" }
        val tzIndex = header.indexOfFirst { it == "tz" || it == "timezone" }
        val hoursIndex = header.indexOfFirst { it == "hours" }

        if (fromIndex == -1 || toIndex == -1) {
            var remainingCount = 0
            while (recordReader.nextRecord(maxRetainedColumns = 0) != null) {
                remainingCount++
            }
            return ImportResult(
                emptyList(),
                remainingCount,
                listOf(ImportWarning.MissingFromToColumns)
            )
        }

        // Parse/validate quotes across every column, but only allocate strings up through the
        // furthest header column Somn actually reads (drops wide trailing movement graphs).
        val maxRetainedColumns = maxOf(
            0,
            fromIndex,
            toIndex,
            ratingIndex,
            commentIndex,
            deepSleepIndex,
            tzIndex,
            hoursIndex
        ) + 1

        val sessions = mutableListOf<SleepSession>()
        var skipped = 0
        var repeatedHeaderRows = 0
        var rowNumber = 0
        val warnings = mutableListOf<ImportWarning>()
        val defaultTimezoneId = TimeZone.getDefault().id
        val validTimezones = HashMap<String, Boolean>()
        val formatCache = HashMap<String, List<SimpleDateFormat>>()

        fun isValidTimezone(id: String): Boolean =
            validTimezones.getOrPut(id) { runCatching { ZoneId.of(id) }.isSuccess }

        fun dateFormatsFor(timezoneId: String): List<SimpleDateFormat> =
            formatCache.getOrPut(timezoneId) {
                val zone = runCatching { TimeZone.getTimeZone(ZoneId.of(timezoneId)) }
                    .getOrDefault(TimeZone.getDefault())
                dateFormats.map { pattern ->
                    SimpleDateFormat(pattern, Locale.US).apply {
                        isLenient = false
                        timeZone = zone
                    }
                }
            }

        while (true) {
            val cols = recordReader.nextRecord(maxRetainedColumns) ?: break
            val currentRowNumber = rowNumber
            rowNumber++

            // Real Sleep as Android exports interleave a repeated header row before each record
            // block, not just once at the top of the file. Skip those without counting them as
            // an import failure. They are not malformed data. They are structural noise.
            val firstCell = cols.firstOrNull()?.trim()?.lowercase(Locale.US)
            if (headerFirstCell != null && firstCell == headerFirstCell) {
                repeatedHeaderRows++
                continue
            }

            // Resolved before timestamp parsing (not after, as in an earlier version of this
            // parser), From/To need the row's own timezone to parse correctly, not just to be
            // labelled with one after the fact.
            val timezoneId = tzIndex.takeIf { it >= 0 }
                ?.let { cols.getOrNull(it)?.trim() }
                ?.takeIf { it.isNotBlank() && isValidTimezone(it) }
                ?: defaultTimezoneId
            val cachedFormats = dateFormatsFor(timezoneId)

            val from = cols.getOrNull(fromIndex)?.let { parseTimestamp(it, cachedFormats) }
            val to = cols.getOrNull(toIndex)?.let { parseTimestamp(it, cachedFormats) }

            if (from == null || to == null || to <= from) {
                skipped++
                if (warnings.size < MAX_WARNINGS) {
                    warnings.add(ImportWarning.UnparseableRow(currentRowNumber + 2))
                }
                continue
            }

            val timeInBedMinutes = ((to - from) / 60_000L).toInt()

            // `Hours` is Sleep as Android's actual *time asleep*, From/To only bounds time in
            // bed. Without it, duration/efficiency are unknown rather than assumed-perfect: a
            // prior version of this parser set sleepDurationMinutes = timeInBedMinutes and
            // sleepEfficiency = 100f unconditionally, which fabricated a perfect night for every
            // imported row and fed a real, persisted, inflated sleep score into the scoring
            // engine for every import.
            val hoursAsleep = hoursIndex.takeIf { it >= 0 }?.let { parseDecimalFloat(cols.getOrNull(it)) }
                ?.takeIf { it >= 0f }
            val sleepDurationMinutes: Int
            val sleepEfficiency: Float
            if (hoursAsleep != null) {
                sleepDurationMinutes = (hoursAsleep * 60).toInt().coerceIn(0, timeInBedMinutes)
                sleepEfficiency = if (timeInBedMinutes > 0) {
                    (sleepDurationMinutes.toFloat() / timeInBedMinutes * 100).coerceIn(0f, 100f)
                } else 0f
            } else {
                // Unknown, not assumed-perfect. Falling back to time-in-bed for duration (better
                // than 0, since the app displays this number directly) while being explicit that
                // efficiency is not known.
                sleepDurationMinutes = timeInBedMinutes
                sleepEfficiency = 0f
            }

            val rating = ratingIndex.takeIf { it >= 0 }?.let { parseDecimalFloat(cols.getOrNull(it)) }
            // Sleep as Android's rating is a 0.0-5.0 float. Somn's moodRating is a 1-5 int scale.
            val moodRating = rating?.let { Math.round(it).coerceIn(0, 5) } ?: 0
            val comment = commentIndex.takeIf { it >= 0 }?.let { cols.getOrNull(it) }?.trim().orEmpty()
            val deepSleepPercent = deepSleepIndex.takeIf { it >= 0 }
                ?.let { parseDecimalFloat(cols.getOrNull(it)) }
                ?.takeIf { it in 0f..100f } ?: 0f

            sessions.add(
                SleepSession(
                    startTimeMillis = from,
                    endTimeMillis = to,
                    sleepDurationMinutes = sleepDurationMinutes,
                    timeInBedMinutes = timeInBedMinutes,
                    sleepEfficiency = sleepEfficiency,
                    moodRating = moodRating,
                    notes = if (comment.isNotBlank()) "Imported from Sleep as Android: $comment" else "Imported from Sleep as Android",
                    isCompleted = true,
                    timezoneId = timezoneId,
                    deepSleepPercent = deepSleepPercent,
                    sessionType = SessionType.MAIN_SLEEP
                )
            )
        }

        if (repeatedHeaderRows > 0) {
            warnings.add(ImportWarning.RepeatedHeaderRows(repeatedHeaderRows))
        }
        if (skipped > 0) {
            warnings.add(0, ImportWarning.SkippedRows(skipped))
        }

        return ImportResult(sessions, skipped, warnings)
    }

    /**
     * Parses floats formatted with either '.' or European decimal ','. If both appear (e.g.
     * "1,234.5" or "1.234,5"), normalizes the decimal separator safely before parsing.
     */
    private fun parseDecimalFloat(raw: String?): Float? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val normalized = when {
            ',' in trimmed && '.' in trimmed -> {
                if (trimmed.lastIndexOf(',') > trimmed.lastIndexOf('.')) {
                    trimmed.replace(".", "").replace(',', '.')
                } else {
                    trimmed.replace(",", "")
                }
            }
            ',' in trimmed -> trimmed.replace(',', '.')
            else -> trimmed
        }
        return normalized.toFloatOrNull()
    }

    /**
     * Reads one physical line bounded by [maxChars] so a malformed file without line breaks
     * fails cleanly with [IOException] rather than exhausting heap memory.
     */
    private fun readBoundedPhysicalLine(reader: BufferedReader, maxChars: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (ch == '\n'.code) {
                return sb.toString()
            }
            if (ch == '\r'.code) {
                reader.mark(1)
                val next = reader.read()
                if (next != '\n'.code && next != -1) {
                    reader.reset()
                }
                return sb.toString()
            }
            if (sb.length >= maxChars) {
                throw IOException("CSV record exceeded $maxChars characters")
            }
            sb.append(ch.toChar())
        }
    }

    /**
     * Streaming RFC 4180 CSV record reader supporting quoted multi-line fields, embedded
     * delimiters, doubled `""` quotes, and bounded per-record character counts without holding
     * the whole file in memory.
     */
    private class StreamingCsvRecordReader(
        private val prefix: String,
        private val reader: BufferedReader,
        private val delimiter: Char
    ) {
        private var prefixIdx = 0
        private var pushback = -1

        private fun readChar(): Int {
            if (pushback != -1) {
                val ch = pushback
                pushback = -1
                return ch
            }
            return if (prefixIdx < prefix.length) prefix[prefixIdx++].code else reader.read()
        }

        fun nextRecord(maxRetainedColumns: Int): List<String>? {
            val fields = if (maxRetainedColumns == 0) mutableListOf() else mutableListOf<String>()
            val current = StringBuilder()
            var inQuotes = false
            var recordChars = 0
            var hasNonBlank = false
            var sawAnyChar = false
            var colIndex = 0

            fun shouldRetain(idx: Int): Boolean =
                maxRetainedColumns < 0 || idx < maxRetainedColumns

            fun finishField() {
                if (shouldRetain(colIndex)) {
                    fields.add(current.toString())
                }
                current.setLength(0)
                colIndex++
            }

            fun chargeChars(count: Int) {
                recordChars += count
                if (recordChars > MAX_RECORD_CHARS) {
                    throw IOException("CSV record exceeded $MAX_RECORD_CHARS characters")
                }
            }

            while (true) {
                val ch = readChar()
                if (ch == -1) {
                    if (!sawAnyChar) return null
                    finishField()
                    return if (hasNonBlank) fields else null
                }
                sawAnyChar = true
                chargeChars(1)
                val c = ch.toChar()
                when {
                    inQuotes && c == '"' -> {
                        val next = readChar()
                        if (next == '"'.code) {
                            chargeChars(1)
                            if (shouldRetain(colIndex)) current.append('"')
                            hasNonBlank = true
                        } else {
                            inQuotes = false
                            if (next != -1) pushback = next
                        }
                    }
                    c == '"' -> inQuotes = !inQuotes
                    c == delimiter && !inQuotes -> finishField()
                    (c == '\n' || c == '\r') && !inQuotes -> {
                        if (c == '\r') {
                            val next = readChar()
                            if (next != '\n'.code && next != -1) pushback = next
                        }
                        finishField()
                        if (hasNonBlank) return fields
                        // Blank record: reset and continue to the next non-blank record.
                        fields.clear()
                        current.setLength(0)
                        recordChars = 0
                        hasNonBlank = false
                        sawAnyChar = false
                        colIndex = 0
                    }
                    else -> {
                        if (!c.isWhitespace()) hasNonBlank = true
                        if (shouldRetain(colIndex)) current.append(c)
                    }
                }
            }
        }
    }

    private val dateFormats = listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd H:mm:ss",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "dd. MM. yyyy H:mm",
        "d. M. yyyy H:mm",
        "dd.MM.yyyy H:mm"
    )

    /** [formats] are bound to the row's own resolved timezone. Parsing in the importing device's zone instead would silently shift every imported timestamp whenever the two differ. */
    private fun parseTimestamp(raw: String, formats: List<SimpleDateFormat>): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        for (format in formats) {
            try {
                return format.parse(trimmed)?.time
            } catch (_: ParseException) {
                // try next pattern
            } catch (_: IllegalArgumentException) {
                // malformed pattern for this input shape, try next
            }
        }
        return null
    }

    private companion object {
        const val MAX_WARNINGS = 20
        const val MAX_RECORD_CHARS = 1024 * 1024
    }
}
