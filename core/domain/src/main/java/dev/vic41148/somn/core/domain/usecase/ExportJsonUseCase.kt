package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import org.json.JSONArray
import org.json.JSONObject

/**
 * DATA-01: exports sleep sessions as a JSON array, Somn's own schema, full-fidelity (unlike
 * [ExportCsvUseCase], every domain field round-trips). Nullable fields are simply omitted from
 * the object rather than written as JSON null, keeping the output compact.
 */
class ExportJsonUseCase {

    operator fun invoke(
        sessions: List<SleepSession>,
        sessionIdsWithEpochs: Set<Long> = emptySet()
    ): String {
        val array = JSONArray()

        for (session in sessions) {
            val obj = JSONObject()
            val effUnestimated = session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs)
            val stagesEstimated = session.hasEstimatedStages()
            obj.put("id", session.id)
            obj.put("startTimeMillis", session.startTimeMillis)
            obj.put("endTimeMillis", session.endTimeMillis)
            obj.put("sleepDurationMinutes", session.sleepDurationMinutes)
            obj.put("timeInBedMinutes", session.timeInBedMinutes)
            obj.put("sleepEfficiency", if (effUnestimated) NOT_ESTIMATED else session.sleepEfficiency.toDouble())
            obj.put("sleepOnsetMinutes", if (effUnestimated) NOT_ESTIMATED else session.sleepOnsetMinutes)
            obj.put("wakeEvents", session.wakeEvents)
            obj.put("deepSleepPercent", if (stagesEstimated) session.deepSleepPercent.toDouble() else NOT_ESTIMATED)
            obj.put("lightSleepPercent", if (stagesEstimated) session.lightSleepPercent.toDouble() else NOT_ESTIMATED)
            obj.put("remSleepPercent", if (stagesEstimated) session.remSleepPercent.toDouble() else NOT_ESTIMATED)
            obj.put("sleepScore", if (effUnestimated) NOT_ESTIMATED else session.sleepScore)
            obj.put("moodRating", session.moodRating)
            obj.put("notes", session.notes)
            obj.put("isCompleted", session.isCompleted)
            obj.put("timezoneId", session.timezoneId)
            obj.put("isHomeSleep", session.isHomeSleep)
            obj.put("alarmUsed", session.alarmUsed)
            session.avgBreathingRateBrpm?.let { obj.put("avgBreathingRateBrpm", it.toDouble()) }
            obj.put("coughEventCount", session.coughEventCount)
            obj.put("isPartial", session.isPartial)
            obj.put("sessionType", session.sessionType.name)
            obj.put("isOversleep", session.isOversleep)
            session.healthConnectRecordId?.let { obj.put("healthConnectRecordId", it) }
            session.editedAtMillis?.let { obj.put("editedAtMillis", it) }

            array.put(obj)
        }

        return array.toString(2)
    }

    private companion object {
        const val NOT_ESTIMATED = "Not estimated"
    }
}
