package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 4.9 (F10): the clinician packet - four RFC 4180 CSVs (sessions, epochs,
 * audio events, per-night quality) the analysis-side counterpart of the
 * single-night epoch export. CRLF endings, US decimal dots, quoting only
 * when a field needs it, timestamps with UTC offsets. Pure JVM so the shape
 * stays unit-tested without Android.
 */
data class ClinicianPacketCsvs(
    val sessionsCsv: String,
    val epochsCsv: String,
    val audioEventsCsv: String,
    val qualityCsv: String
) {
    /** The four CSVs zipped under their canonical names, ready for SAF/docs. */
    fun toZipBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            listOf(
                "sessions.csv" to sessionsCsv,
                "epochs.csv" to epochsCsv,
                "audio_events.csv" to audioEventsCsv,
                "quality.csv" to qualityCsv
            ).forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

class ExportClinicianPacketUseCase(
    /** F-11: has_clip must reflect files on this device, not donor-install paths. */
    private val clipFileExists: (String) -> Boolean = { path -> java.io.File(path).exists() }
) {

    fun build(
        sessions: List<SleepSession>,
        epochsBySessionId: Map<Long, List<SleepEpoch>>,
        audioBySessionId: Map<Long, List<AudioEvent>>,
        zone: ZoneId = ZoneId.systemDefault()
    ): ClinicianPacketCsvs {
        val completed = sessions.filter { it.isCompleted }.sortedBy { it.startTimeMillis }
        return ClinicianPacketCsvs(
            sessionsCsv = sessionsCsv(completed, epochsBySessionId, zone),
            epochsCsv = epochsCsv(completed, epochsBySessionId, zone),
            audioEventsCsv = audioEventsCsv(completed, audioBySessionId, zone),
            qualityCsv = qualityCsv(completed, epochsBySessionId, zone)
        )
    }

    private fun sessionsCsv(
        sessions: List<SleepSession>,
        epochsBySessionId: Map<Long, List<SleepEpoch>>,
        zone: ZoneId
    ): String = buildString {
        append(SESSIONS_HEADER).append(CRLF)
        for (session in sessions) {
            val epochs = epochsBySessionId[session.id].orEmpty()
            val unestimated = efficiencyNotEstimated(epochs)
            val effText = if (unestimated) "" else usPercent(session.sleepEfficiency)
            val scoreText = if (unestimated) "" else session.sleepScore.toString()
            val onsetText = if (unestimated) "" else session.sleepOnsetMinutes.toString()
            append(session.id.toString()).append(',')
                .append(csvField(iso(session.startTimeMillis, zone))).append(',')
                .append(csvField(iso(session.endTimeMillis, zone))).append(',')
                .append(session.sleepDurationMinutes).append(',')
                .append(session.timeInBedMinutes).append(',')
                .append(csvField(effText)).append(',')
                .append(csvField(session.sessionType.name)).append(',')
                .append(session.alarmUsed).append(',')
                .append(scoreText).append(',')
                .append(session.moodRating).append(',')
                .append(session.wakeEvents).append(',')
                .append(onsetText).append(',')
                .append(csvField(session.timezoneId)).append(',')
                .append(csvField(session.editedAtMillis?.let { iso(it, zone) } ?: "")).append(',')
                .append(csvField(session.notes))
                .append(CRLF)
        }
    }

    private fun epochsCsv(
        sessions: List<SleepSession>,
        epochsBySessionId: Map<Long, List<SleepEpoch>>,
        zone: ZoneId
    ): String = buildString {
        append(EPOCHS_HEADER).append(CRLF)
        for (session in sessions) {
            for (epoch in epochsBySessionId[session.id].orEmpty().sortedBy { it.timestampMillis }) {
                append(epoch.sessionId.toString()).append(',')
                    .append(csvField(iso(epoch.timestampMillis, zone))).append(',')
                    .append(csvField(epoch.stage.name)).append(',')
                    .append(csvField(usValue(epoch.movementMagnitude))).append(',')
                    .append(csvField(usValue(epoch.movementVariability))).append(',')
                    // F-12: per-epoch audio margin over the noise floor, blank when unmeasured.
                    .append(csvField(epoch.audioMarginDb?.let { usValue(it) } ?: ""))
                    .append(CRLF)
            }
        }
    }

    private fun audioEventsCsv(
        sessions: List<SleepSession>,
        audioBySessionId: Map<Long, List<AudioEvent>>,
        zone: ZoneId
    ): String = buildString {
        append(AUDIO_HEADER).append(CRLF)
        for (session in sessions) {
            for (event in audioBySessionId[session.id].orEmpty().sortedBy { it.timestampMillis }) {
                append(event.sessionId.toString()).append(',')
                    .append(csvField(iso(event.timestampMillis, zone))).append(',')
                    .append(csvField(event.type.name)).append(',')
                    .append(event.durationSeconds).append(',')
                    .append(event.intensityDecibels).append(',')
                    .append(event.clipPath?.let { clipFileExists(it) } ?: false).append(',')
                    .append(event.excludedFromStats).append(',')
                    .append(csvField(event.rawLabel.orEmpty())).append(',')
                    .append(csvField(event.confidence?.let { usScore(it) } ?: "")).append(',')
                    .append(csvField(event.snoreProbability?.let { usScore(it) } ?: ""))
                    .append(CRLF)
            }
        }
    }

    private fun qualityCsv(
        sessions: List<SleepSession>,
        epochsBySessionId: Map<Long, List<SleepEpoch>>,
        zone: ZoneId
    ): String = buildString {
        append(QUALITY_HEADER).append(CRLF)
        for (session in sessions) {
            val epochs = epochsBySessionId[session.id].orEmpty()
            val knownPercent = if (epochs.isEmpty()) {
                0f
            } else {
                epochs.count { it.stage != SleepStage.UNKNOWN } * 100f / epochs.size
            }
            val unestimated = efficiencyNotEstimated(epochs)
            val effText = if (unestimated) "" else usPercent(session.sleepEfficiency)
            val scoreText = if (unestimated) "" else session.sleepScore.toString()
            val date = Instant.ofEpochMilli(session.startTimeMillis).atZone(zone).toLocalDate()
            append(session.id.toString()).append(',')
                .append(csvField(date.toString())).append(',')
                .append(session.sleepDurationMinutes).append(',')
                .append(csvField(effText)).append(',')
                .append(scoreText).append(',')
                .append(epochs.size).append(',')
                .append(csvField(usPercent(knownPercent))).append(',')
                .append(csvField(session.avgBreathingRateBrpm?.let { usPercent(it) } ?: "")).append(',')
                .append(session.coughEventCount).append(',')
                .append(session.alarmUsed).append(',')
                .append(csvField(session.sessionType.name))
                .append(CRLF)
        }
    }

    private fun iso(millis: Long, zone: ZoneId): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
            OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), zone)
        )

    /** Percent/BPM fields: one decimal is plenty and keeps rows readable. */
    private fun usPercent(value: Float): String = String.format(Locale.US, "%.1f", value)

    /** Movement values: sub-0.1 by nature, so six decimals like the epoch CSV. */
    private fun usValue(value: Float): String = String.format(Locale.US, "%f", value)

    /** Classifier probabilities: four decimals keep threshold audits exact without noise. */
    private fun usScore(value: Float): String = String.format(Locale.US, "%.4f", value)

    private companion object {
        const val CRLF = "\r\n"
        const val SESSIONS_HEADER =
            "session_id,start_iso,end_iso,duration_minutes,time_in_bed_minutes," +
                "efficiency_percent,session_type,alarm_used,sleep_score,mood_rating," +
                "wake_events,sleep_onset_minutes,timezone_id,edited_at_iso,notes"
        const val EPOCHS_HEADER =
            "session_id,timestamp_iso_with_offset,stage,movement_magnitude,movement_variability,audio_margin_db"
        const val AUDIO_HEADER =
            "session_id,timestamp_iso_with_offset,type,duration_seconds,intensity_db,has_clip,excluded_from_stats," +
                "raw_label,confidence,snore_probability"
        const val QUALITY_HEADER =
            "session_id,date_iso,duration_minutes,efficiency_percent,sleep_score," +
                "epoch_count,known_stage_percent,avg_breathing_rate_brpm,cough_event_count,alarm_used,session_type"
    }
}

/** RFC 4180 quoting: quote only when the field contains comma, quote, CR, or LF. */
internal fun rfc4180Field(value: String): String =
    if (value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
        "\"" + value.replace("\"", "\"\"") + "\""
    } else {
        value
    }

private fun csvField(value: String): String = rfc4180Field(value)
