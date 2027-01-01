package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports sleep sessions to CSV format.
 */
class ExportCsvUseCase {

    companion object {
        private const val HEADER = "Date,Bedtime,Wake Time,Duration (min),Efficiency (%),Deep Sleep (%),Light Sleep (%),Wake Events,Mood,Notes,Score,session_type"
    }

    operator fun invoke(
        sessions: List<SleepSession>,
        sessionIdsWithEpochs: Set<Long> = emptySet()
    ): String {
        val sb = StringBuilder()
        sb.appendLine(HEADER)

        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val timeFormat = SimpleDateFormat("HH:mm", Locale.US)

        for (session in sessions) {
            if (!session.isCompleted) continue

            val date = dateFormat.format(Date(session.startTimeMillis))
            val bedtime = timeFormat.format(Date(session.startTimeMillis))
            val wakeTime = timeFormat.format(Date(session.endTimeMillis))
            // The notes field is wrapped in quotes below, so commas/newlines are already safe,
            // but a literal `"` in the user's note (unescaped) would prematurely close that
            // quoted field and corrupt every column after it for the rest of the row. RFC4180
            // escapes an embedded quote as a doubled `""`.
            val notes = session.notes.replace("\n", " ").replace("\"", "\"\"")
            val unestimated = session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs)
            val efficiencyText = if (unestimated) {
                ""
            } else {
                // Locale.US is load-bearing: default-locale formatting in comma-decimal
                // locales emits "90,5", splitting one field into two and corrupting the row.
                String.format(Locale.US, "%.1f", session.sleepEfficiency)
            }
            val scoreText = if (unestimated) "" else session.sleepScore.toString()
            val stagesEstimated = session.hasEstimatedStages()
            val deepText = if (stagesEstimated) String.format(Locale.US, "%.1f", session.deepSleepPercent) else ""
            val lightText = if (stagesEstimated) String.format(Locale.US, "%.1f", session.lightSleepPercent) else ""

            sb.appendLine(
                "$date,$bedtime,$wakeTime," +
                "${session.sleepDurationMinutes},$efficiencyText," +
                "$deepText,$lightText," +
                "${session.wakeEvents},${session.moodRating}," +
                "\"$notes\",$scoreText,${session.sessionType.name}"
            )
        }

        return sb.toString()
    }
}
