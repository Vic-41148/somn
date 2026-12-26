package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.ImportResult
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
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

    operator fun invoke(csv: String): ImportResult {
        val cleaned = csv.removePrefix("\uFEFF")
        if (cleaned.isBlank()) {
            return ImportResult(emptyList(), 0, listOf("File is empty."))
        }

        val firstPhysicalLine = cleaned.lineSequence().firstOrNull { it.isNotBlank() }
            ?: return ImportResult(emptyList(), 0, listOf("File is empty."))
        val delimiter = if (firstPhysicalLine.count { it == ';' } >= firstPhysicalLine.count { it == ',' }) ';' else ','
        val records = splitRecords(cleaned, delimiter)
        if (records.isEmpty()) {
            return ImportResult(emptyList(), 0, listOf("File is empty."))
        }

        val header = records.first().map { it.trim().lowercase(Locale.US) }
        val headerFirstCell = header.firstOrNull()

        val fromIndex = header.indexOfFirst { it == "from" }
        val toIndex = header.indexOfFirst { it == "to" }
        val ratingIndex = header.indexOfFirst { it == "rating" }
        val commentIndex = header.indexOfFirst { it == "comment" }
        val deepSleepIndex = header.indexOfFirst { it == "deepsleep" }
        val tzIndex = header.indexOfFirst { it == "tz" || it == "timezone" }
        val hoursIndex = header.indexOfFirst { it == "hours" }

        if (fromIndex == -1 || toIndex == -1) {
            return ImportResult(
                emptyList(),
                records.size - 1,
                listOf(
                    "Couldn't find 'From'/'To' columns in the header. This doesn't look like a " +
                        "Sleep as Android sleep-export.csv, or its format has changed since this " +
                        "importer was written."
                )
            )
        }

        val sessions = mutableListOf<SleepSession>()
        var skipped = 0
        var repeatedHeaderRows = 0
        val warnings = mutableListOf<String>()

        for ((rowNumber, cols) in records.drop(1).withIndex()) {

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
            val timezoneId = resolveTimezoneId(tzIndex, cols)
            val zone = runCatching { TimeZone.getTimeZone(ZoneId.of(timezoneId)) }.getOrDefault(TimeZone.getDefault())

            val from = cols.getOrNull(fromIndex)?.let { parseTimestamp(it, zone) }
            val to = cols.getOrNull(toIndex)?.let { parseTimestamp(it, zone) }

            if (from == null || to == null || to <= from) {
                skipped++
                if (warnings.size < MAX_WARNINGS) {
                    warnings.add("Row ${rowNumber + 2}: unparseable or invalid From/To timestamps, skipped.")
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
            warnings.add("Ignored $repeatedHeaderRows repeated header row(s) embedded in the file (normal for Sleep as Android exports).")
        }
        if (skipped > 0) {
            warnings.add(0, "$skipped row(s) could not be imported (see below).")
        }

        return ImportResult(sessions, skipped, warnings)
    }

    /**
     * ZoneId.of (not TimeZone.getTimeZone, which silently falls back to GMT and never fails),
     * every existing consumer of session.timezoneId validates it this same way
     * (ChronotypeAssessmentUseCase, SocialJetLagUseCase, SeasonalAnalysisUseCase), so matching
     * that convention here keeps a garbage timezoneId from ever reaching a consumer in the first
     * place, rather than relying on each consumer's own guard to catch it downstream.
     */
    private fun resolveTimezoneId(tzIndex: Int, cols: List<String>): String =
        tzIndex.takeIf { it >= 0 }
            ?.let { cols.getOrNull(it)?.trim() }
            ?.takeIf { it.isNotBlank() && runCatching { ZoneId.of(it) }.isSuccess }
            ?: TimeZone.getDefault().id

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
     * RFC4180 CSV record splitter that supports quoted multi-line fields, embedded delimiters,
     * and doubled `""` quotes without shearing records mid-comment.
     */
    private fun splitRecords(text: String, delimiter: Char): List<List<String>> {
        val records = mutableListOf<List<String>>()
        var fields = mutableListOf<String>()
        var current = StringBuilder()
        var inQuotes = false
        var i = 0

        fun finishRecord() {
            fields.add(current.toString())
            current = StringBuilder()
            if (fields.any { it.isNotBlank() }) {
                records.add(fields)
            }
            fields = mutableListOf()
        }

        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    current.append('"')
                    i++
                }
                c == '"' -> inQuotes = !inQuotes
                c == delimiter && !inQuotes -> {
                    fields.add(current.toString())
                    current = StringBuilder()
                }
                (c == '\n' || c == '\r') && !inQuotes -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') {
                        i++
                    }
                    finishRecord()
                }
                else -> current.append(c)
            }
            i++
        }
        if (current.isNotEmpty() || fields.isNotEmpty()) {
            finishRecord()
        }
        return records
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

    /** [zone] is the row's own resolved timezone. Parsing in the importing device's zone instead would silently shift every imported timestamp whenever the two differ. */
    private fun parseTimestamp(raw: String, zone: TimeZone): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        for (pattern in dateFormats) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.isLenient = false
                format.timeZone = zone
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
    }
}
