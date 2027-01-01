package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.ZoneId
import java.util.zip.ZipInputStream

/**
 * 4.9 (F10): the clinician packet is four RFC 4180 CSVs in one ZIP. Quoting,
 * CRLF endings, stable headers, and per-night signal-quality rows are the
 * contract a clinician's spreadsheet import depends on.
 */
class ExportClinicianPacketUseCaseTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val useCase = ExportClinicianPacketUseCase()

    private fun session(
        id: Long = 7L,
        startMillis: Long = 1_767_841_200_000L,
        notes: String = "plain note"
    ): SleepSession = SleepSession(
        id = id,
        startTimeMillis = startMillis,
        endTimeMillis = startMillis + 7 * 60 * 60 * 1000L,
        sleepDurationMinutes = 420,
        timeInBedMinutes = 450,
        sleepEfficiency = 93.3f,
        sleepScore = 82,
        moodRating = 4,
        wakeEvents = 2,
        sleepOnsetMinutes = 12,
        notes = notes,
        isCompleted = true,
        timezoneId = "UTC",
        avgBreathingRateBrpm = 14.5f,
        coughEventCount = 1
    )

    private fun epochs(sessionId: Long = 7L): List<SleepEpoch> = listOf(
        SleepEpoch(sessionId = sessionId, timestampMillis = 1_767_841_200_000L,
            stage = SleepStage.DEEP, movementMagnitude = 0.02f, movementVariability = 0.01f,
            audioMarginDb = 1.5f),
        SleepEpoch(sessionId = sessionId, timestampMillis = 1_767_841_230_000L,
            stage = SleepStage.UNKNOWN, movementMagnitude = 0.5f, movementVariability = 0.4f),
        SleepEpoch(sessionId = sessionId, timestampMillis = 1_767_841_260_000L,
            stage = SleepStage.LIGHT, movementMagnitude = 0.12f, movementVariability = 0.04f,
            audioMarginDb = -0.5f)
    )

    private fun audioEvents(sessionId: Long = 7L): List<AudioEvent> = listOf(
        AudioEvent(
            sessionId = sessionId,
            timestampMillis = 1_767_842_000_000L,
            durationSeconds = 4,
            type = AudioEventType.SNORE,
            intensityDecibels = 61,
            clipPath = "/files/sleep_snore_7.wav"
        )
    )

    @Test
    fun packetHasStableHeadersAndCrlfEndings() {
        val packet = useCase.build(
            sessions = listOf(session()),
            epochsBySessionId = mapOf(7L to epochs()),
            audioBySessionId = mapOf(7L to audioEvents()),
            zone = zone
        )

        assertEquals(
            "session_id,start_iso,end_iso,duration_minutes,time_in_bed_minutes," +
                "efficiency_percent,session_type,alarm_used,sleep_score,mood_rating," +
                "wake_events,sleep_onset_minutes,timezone_id,edited_at_iso,notes",
            packet.sessionsCsv.lineSequence().first()
        )
        assertEquals(
            "session_id,timestamp_iso_with_offset,stage,movement_magnitude,movement_variability,audio_margin_db",
            packet.epochsCsv.lineSequence().first()
        )
        // F-12: audio margin values present, blank where unmeasured.
        assertTrue(packet.epochsCsv, packet.epochsCsv.contains("0.010000,1.500000"))
        assertTrue(packet.epochsCsv, packet.epochsCsv.contains("0.040000,-0.500000"))
        assertEquals(
            "session_id,timestamp_iso_with_offset,type,duration_seconds,intensity_db,has_clip,excluded_from_stats," +
                "raw_label,confidence,snore_probability",
            packet.audioEventsCsv.lineSequence().first()
        )
        assertEquals(
            "session_id,date_iso,duration_minutes,efficiency_percent,sleep_score," +
                "epoch_count,known_stage_percent,avg_breathing_rate_brpm,cough_event_count,alarm_used,session_type",
            packet.qualityCsv.lineSequence().first()
        )
        for (csv in listOf(packet.sessionsCsv, packet.epochsCsv, packet.audioEventsCsv, packet.qualityCsv)) {
            assertTrue("CSV must use CRLF: $csv", csv.endsWith("\r\n"))
            assertTrue("no bare LF allowed: $csv", !csv.replace("\r\n", "").contains("\n"))
        }
    }

    @Test
    fun notesWithCommaQuoteAndNewlineAreRfc4180Quoted() {
        val packet = useCase.build(
            sessions = listOf(session(notes = "a,\"b\"\nc")),
            epochsBySessionId = emptyMap(),
            audioBySessionId = emptyMap(),
            zone = zone
        )

        // The field is quoted, inner quotes doubled, newline preserved inside quotes.
        assertTrue(packet.sessionsCsv, packet.sessionsCsv.contains("\"a,\"\"b\"\"\nc\""))
    }

    @Test
    fun qualityRowReportsKnownStageCoverage() {
        val packet = useCase.build(
            sessions = listOf(session()),
            epochsBySessionId = mapOf(7L to epochs()),
            audioBySessionId = mapOf(7L to audioEvents()),
            zone = zone
        )
        val qualityRow = packet.qualityCsv.lines().filter { it.isNotEmpty() }.drop(1).single()

        // 2 of 3 epochs have a known stage.
        assertTrue(qualityRow, qualityRow.contains("66.7"))
        assertTrue(qualityRow, qualityRow.contains("14.5"))
        assertTrue(qualityRow, qualityRow.contains(",1,"))
        // session_type closes the row (default fixture is a main sleep).
        assertTrue(qualityRow, qualityRow.endsWith(",MAIN_SLEEP"))
    }

    @Test
    fun qualityRowCarriesDiarySessionType() {
        val diary = session().copy(
            sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY
        )
        val packet = useCase.build(
            sessions = listOf(diary),
            epochsBySessionId = emptyMap(),
            audioBySessionId = emptyMap(),
            zone = zone
        )
        val qualityRow = packet.qualityCsv.lines().filter { it.isNotEmpty() }.drop(1).single()

        assertTrue(qualityRow, qualityRow.endsWith(",DIARY"))
    }

    @Test
    fun audioRowReportsClipPresence() {
        val packet = ExportClinicianPacketUseCase(clipFileExists = { true }).build(
            sessions = listOf(session()),
            epochsBySessionId = emptyMap(),
            audioBySessionId = mapOf(7L to audioEvents()),
            zone = zone
        )

        assertTrue(packet.audioEventsCsv, packet.audioEventsCsv.contains("SNORE,4,61,true,false"))
    }

    @Test
    fun audioRowReportsExcludedFromStatsFlag() {
        val events = listOf(
            audioEvents().single(),
            AudioEvent(
                sessionId = 7L,
                timestampMillis = 1_767_842_100_000L,
                durationSeconds = 2,
                type = AudioEventType.AMBIENT,
                intensityDecibels = 42,
                excludedFromStats = true
            )
        )
        val packet = ExportClinicianPacketUseCase(clipFileExists = { false }).build(
            sessions = listOf(session()),
            epochsBySessionId = emptyMap(),
            audioBySessionId = mapOf(7L to events),
            zone = zone
        )

        assertTrue(packet.audioEventsCsv, packet.audioEventsCsv.contains("SNORE,4,61,false,false"))
        assertTrue(packet.audioEventsCsv, packet.audioEventsCsv.contains("AMBIENT,2,42,false,true"))
    }

    @Test
    fun audioRowReportsRawLabelConfidenceAndSnoreProbabilityWithRfc4180Quoting() {
        val events = listOf(
            AudioEvent(
                sessionId = 7L,
                timestampMillis = 1_767_842_000_000L,
                durationSeconds = 5,
                type = AudioEventType.TALK,
                intensityDecibels = 52,
                rawLabel = "Child speech, kid speaking",
                confidence = 0.875f,
                snoreProbability = 0.6125f
            ),
            AudioEvent(
                sessionId = 7L,
                timestampMillis = 1_767_842_100_000L,
                durationSeconds = 2,
                type = AudioEventType.SNORE,
                intensityDecibels = 49
            )
        )
        val packet = ExportClinicianPacketUseCase(clipFileExists = { false }).build(
            sessions = listOf(session()),
            epochsBySessionId = emptyMap(),
            audioBySessionId = mapOf(7L to events),
            zone = zone
        )
        val rows = packet.audioEventsCsv.lines().filter { it.isNotEmpty() }.drop(1)
        assertEquals(2, rows.size)
        assertTrue(rows[0], rows[0].endsWith(",TALK,5,52,false,false,\"Child speech, kid speaking\",0.8750,0.6125"))
        assertTrue(rows[1], rows[1].endsWith(",SNORE,2,49,false,false,,,"))
    }

    @Test
    fun audioRowReportsMissingClipAsFalseEvenWithDonorPath() {
        // F-11: a restored backup carries the donor install's clipPath strings;
        // has_clip must be false when no such file exists on this device.
        val packet = ExportClinicianPacketUseCase(clipFileExists = { false }).build(
            sessions = listOf(session()),
            epochsBySessionId = emptyMap(),
            audioBySessionId = mapOf(7L to audioEvents()),
            zone = zone
        )

        assertTrue(packet.audioEventsCsv, packet.audioEventsCsv.contains("SNORE,4,61,false"))
    }

    @Test
    fun defaultClipCheckUsesRealFileExistence() {
        val packet = useCase.build(
            sessions = listOf(session()),
            epochsBySessionId = emptyMap(),
            audioBySessionId = mapOf(7L to audioEvents()),
            zone = zone
        )

        // "/files/sleep_snore_7.wav" does not exist in the test environment.
        assertTrue(packet.audioEventsCsv, packet.audioEventsCsv.contains("SNORE,4,61,false"))
    }

    @Test
    fun zipContainsExactlyTheFourCsvs() {
        val packet = useCase.build(
            sessions = listOf(session()),
            epochsBySessionId = mapOf(7L to epochs()),
            audioBySessionId = mapOf(7L to audioEvents()),
            zone = zone
        )

        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(packet.toZipBytes())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                entry = zip.nextEntry
            }
        }

        assertEquals(
            setOf("sessions.csv", "epochs.csv", "audio_events.csv", "quality.csv"),
            entries.keys
        )
        assertEquals(packet.sessionsCsv, entries["sessions.csv"])
        assertEquals(packet.qualityCsv, entries["quality.csv"])
    }

    @Test
    fun emptyHistoryStillProducesHeadersOnlyPacket() {
        val packet = useCase.build(emptyList(), emptyMap(), emptyMap(), zone)

        // Header line only, still CRLF-terminated.
        for (csv in listOf(packet.sessionsCsv, packet.epochsCsv, packet.audioEventsCsv, packet.qualityCsv)) {
            assertEquals(1, csv.lineSequence().count { it.isNotEmpty() })
            assertTrue(csv.endsWith("\r\n"))
        }
    }
}
