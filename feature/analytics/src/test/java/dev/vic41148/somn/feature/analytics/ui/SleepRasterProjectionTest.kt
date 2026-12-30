package dev.vic41148.somn.feature.analytics.ui

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 3.7 (#211): 48h double-plotted raster projection. A night crossing midnight
 * must read as one continuous diagonal: clipped into the tail of its start
 * day's 48h row and the head of the next row, with naps and alarm nights
 * coded apart, and DST days measured in absolute minutes.
 */
class SleepRasterProjectionTest {

    private val utc: ZoneId = ZoneId.of("UTC")

    private fun session(
        start: LocalDateTime,
        end: LocalDateTime,
        zone: ZoneId = utc,
        alarmUsed: Boolean = false,
        type: SessionType = SessionType.MAIN_SLEEP,
        id: Long = 1L
    ): SleepSession {
        val startMillis = start.atZone(zone).toInstant().toEpochMilli()
        val endMillis = end.atZone(zone).toInstant().toEpochMilli()
        return SleepSession(
            id = id,
            startTimeMillis = startMillis,
            endTimeMillis = endMillis,
            sleepDurationMinutes = ((endMillis - startMillis) / 60_000L).toInt(),
            isCompleted = true,
            alarmUsed = alarmUsed,
            sessionType = type
        )
    }

    @Test
    fun midnightCrossingNightDoublePlotsIn48hRows() {
        val night = session(
            LocalDateTime.of(2026, 1, 5, 23, 0),
            LocalDateTime.of(2026, 1, 6, 7, 0)
        )

        val rows = rasterRows(
            sessions = listOf(night),
            zone = utc,
            spanHours = 48,
            rowCount = 3,
            anchorDate = LocalDate.of(2026, 1, 6)
        )

        assertEquals(3, rows.size)
        assertEquals(LocalDate.of(2026, 1, 6), rows.last().date)
        val startDayRow = rows.first { it.date == LocalDate.of(2026, 1, 5) }
        val segment = startDayRow.segments.single()
        assertEquals(23 * 60f, segment.startMinute, 0.01f)
        // 23:00 + 8h of sleep = minute 1860 of the 48h window (07:00 next day).
        assertEquals(31 * 60f, segment.endMinute, 0.01f)

        val nextDayRow = rows.first { it.date == LocalDate.of(2026, 1, 6) }
        val head = nextDayRow.segments.single()
        assertEquals(0f, head.startMinute, 0.01f)
        assertEquals(7 * 60f, head.endMinute, 0.01f)
    }

    @Test
    fun span24ClipsAtMidnight() {
        val night = session(
            LocalDateTime.of(2026, 1, 5, 23, 0),
            LocalDateTime.of(2026, 1, 6, 7, 0)
        )

        val rows = rasterRows(
            sessions = listOf(night),
            zone = utc,
            spanHours = 24,
            rowCount = 2,
            anchorDate = LocalDate.of(2026, 1, 6)
        )

        val startDay = rows.first { it.date == LocalDate.of(2026, 1, 5) }.segments.single()
        assertEquals(23 * 60f, startDay.startMinute, 0.01f)
        assertEquals(24 * 60f, startDay.endMinute, 0.01f)
    }

    @Test
    fun napsAndAlarmNightsAreCodedApartFromNaturalNights() {
        val natural = session(
            LocalDateTime.of(2026, 1, 5, 23, 0), LocalDateTime.of(2026, 1, 6, 7, 0), id = 1L
        )
        val alarm = session(
            LocalDateTime.of(2026, 1, 6, 23, 0), LocalDateTime.of(2026, 1, 7, 7, 0),
            alarmUsed = true, id = 2L
        )
        val nap = session(
            LocalDateTime.of(2026, 1, 6, 14, 0), LocalDateTime.of(2026, 1, 6, 15, 0),
            type = SessionType.NAP, id = 3L
        )
        val commute = session(
            LocalDateTime.of(2026, 1, 6, 17, 0), LocalDateTime.of(2026, 1, 6, 17, 45),
            type = SessionType.COMMUTE, id = 4L
        )

        val rows = rasterRows(
            sessions = listOf(natural, alarm, nap, commute),
            zone = utc,
            spanHours = 24,
            rowCount = 3,
            anchorDate = LocalDate.of(2026, 1, 7)
        )
        val kindsById = rows.flatMap { it.segments }
            .associate { it.sessionId to it.kind }

        assertEquals(RasterKind.NATURAL, kindsById[1L])
        assertEquals(RasterKind.ALARM, kindsById[2L])
        assertEquals(RasterKind.NAP, kindsById[3L])
        assertEquals(RasterKind.NAP, kindsById[4L])
    }

    @Test
    fun dstSpringForwardDayMeasuresAbsoluteMinutes() {
        val berlin = ZoneId.of("Europe/Berlin")
        // Night of the 2026 spring-forward: 23:00 CET -> 07:00 CEST is 7 absolute
        // hours even though the clock spans 8. The Mar 29 row must end at 360
        // absolute minutes, not a naive 420 wall-clock minutes.
        val night = session(
            LocalDateTime.of(2026, 3, 28, 23, 0),
            LocalDateTime.of(2026, 3, 29, 7, 0),
            zone = berlin
        )

        val rows = rasterRows(
            sessions = listOf(night),
            zone = berlin,
            spanHours = 24,
            rowCount = 2,
            anchorDate = LocalDate.of(2026, 3, 29)
        )
        val mar29 = rows.first { it.date == LocalDate.of(2026, 3, 29) }.segments.single()

        assertEquals(0f, mar29.startMinute, 0.01f)
        assertEquals(360f, mar29.endMinute, 0.01f)
    }

    // E1 DST regression: both transition kinds in both zones must project by
    // elapsed minutes with positive widths and no dropped session.

    @Test
    fun dstSpringForwardNightInNewYorkMeasuresAbsoluteMinutes() {
        val newYork = ZoneId.of("America/New_York")
        // Mar 8 row: midnight EST -> 07:00 EDT is 6 absolute hours (23h day).
        val night = session(
            LocalDateTime.of(2026, 3, 7, 23, 0),
            LocalDateTime.of(2026, 3, 8, 7, 0),
            zone = newYork
        )

        val rows = rasterRows(
            sessions = listOf(night),
            zone = newYork,
            spanHours = 24,
            rowCount = 2,
            anchorDate = LocalDate.of(2026, 3, 8)
        )
        val mar8 = rows.first { it.date == LocalDate.of(2026, 3, 8) }.segments.single()

        assertEquals(0f, mar8.startMinute, 0.01f)
        assertEquals(360f, mar8.endMinute, 0.01f)
        assertTrue(mar8.endMinute > mar8.startMinute)
        assertEquals(1, distinctRecordedSessionCount(rows))
    }

    @Test
    fun dstFallBackNightInNewYorkMeasuresAbsoluteMinutes() {
        val newYork = ZoneId.of("America/New_York")
        // Nov 1 row: midnight EDT -> 07:00 EST is 8 absolute hours (25h day).
        val night = session(
            LocalDateTime.of(2026, 10, 31, 23, 0),
            LocalDateTime.of(2026, 11, 1, 7, 0),
            zone = newYork
        )

        val rows = rasterRows(
            sessions = listOf(night),
            zone = newYork,
            spanHours = 24,
            rowCount = 2,
            anchorDate = LocalDate.of(2026, 11, 1)
        )
        val nov1 = rows.first { it.date == LocalDate.of(2026, 11, 1) }.segments.single()

        assertEquals(0f, nov1.startMinute, 0.01f)
        assertEquals(480f, nov1.endMinute, 0.01f)
        assertTrue(nov1.endMinute > nov1.startMinute)
        assertEquals(1, distinctRecordedSessionCount(rows))
    }

    @Test
    fun dstFallBackNightInBerlinMeasuresAbsoluteMinutesIn48hRows() {
        val berlin = ZoneId.of("Europe/Berlin")
        // 23:00 CEST -> 07:00 CET is 9 absolute hours; in the Oct 24 row the
        // night runs to minute 23:00 + 9h = 1920 of the 48h window.
        val night = session(
            LocalDateTime.of(2026, 10, 24, 23, 0),
            LocalDateTime.of(2026, 10, 25, 7, 0),
            zone = berlin
        )

        val rows = rasterRows(
            sessions = listOf(night),
            zone = berlin,
            spanHours = 48,
            rowCount = 2,
            anchorDate = LocalDate.of(2026, 10, 25)
        )
        val oct24 = rows.first { it.date == LocalDate.of(2026, 10, 24) }.segments.single()
        val oct25 = rows.first { it.date == LocalDate.of(2026, 10, 25) }.segments.single()

        assertEquals(23 * 60f, oct24.startMinute, 0.01f)
        assertEquals(32 * 60f, oct24.endMinute, 0.01f)
        assertEquals(0f, oct25.startMinute, 0.01f)
        assertEquals(480f, oct25.endMinute, 0.01f)
        assertTrue(rows.flatMap { it.segments }.all { it.endMinute > it.startMinute })
        assertEquals(1, distinctRecordedSessionCount(rows))
    }

    @Test
    fun rtlMirrorsTheAxis() {
        assertEquals(0f, rasterX(fraction = 1f, widthPx = 100f, rtl = true), 0.01f)
        assertEquals(100f, rasterX(fraction = 0f, widthPx = 100f, rtl = true), 0.01f)
        assertEquals(25f, rasterX(fraction = 0.25f, widthPx = 100f, rtl = false), 0.01f)
        assertEquals(75f, rasterX(fraction = 0.25f, widthPx = 100f, rtl = true), 0.01f)
    }

    @Test
    fun rowsAreOldestFirstWithNewestLast() {
        val rows = rasterRows(
            sessions = emptyList(),
            zone = utc,
            spanHours = 48,
            rowCount = 4,
            anchorDate = LocalDate.of(2026, 1, 10)
        )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 7), LocalDate.of(2026, 1, 8),
                LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 10)
            ),
            rows.map { it.date }
        )
        assertTrue(rows.all { it.segments.isEmpty() })
    }

    @Test
    fun twoProcessPredictionProjectsSiestaAndBedtimeOverlays() {
        val night = session(
            LocalDateTime.of(2026, 1, 9, 23, 0),
            LocalDateTime.of(2026, 1, 10, 7, 0)
        )
        val prediction = dev.vic41148.somn.core.domain.usecase.TwoProcessAlertnessUseCase()
            .predict(listOf(night), freeRunning = false, zone = utc)!!

        val overlays = rasterPredictionSegments(
            prediction = prediction,
            rowDate = LocalDate.of(2026, 1, 10),
            zone = utc,
            spanHours = 48
        )

        val kinds = overlays.map { it.kind }.toSet()
        assertEquals(setOf(RasterKind.PREDICTED_SIESTA, RasterKind.PREDICTED_SLEEP), kinds)
        val bedtime = overlays.first { it.kind == RasterKind.PREDICTED_SLEEP }
        // 07:00 wake + 15.5h = 22:30 (1350 min); +16.5h = 23:30 (1410 min).
        assertEquals(1350f, bedtime.startMinute, 1f)
        assertEquals(1410f, bedtime.endMinute, 1f)
    }

    @Test
    fun summaryCountsDistinctRecordedSessionsNotSegmentsOrPredictions() {
        // F-5: 1 recorded session (double-plotted across 48h rows) + 2 predicted
        // overlays must summarize as 1 session, not "4 sleep blocks".
        val night = session(
            LocalDateTime.of(2026, 1, 9, 23, 0),
            LocalDateTime.of(2026, 1, 10, 7, 0)
        )
        val sessions = listOf(night)
        val rows = rasterRows(sessions, utc, spanHours = 48, rowCount = 14, anchorDate = LocalDate.of(2026, 1, 10))
        val prediction = dev.vic41148.somn.core.domain.usecase.TwoProcessAlertnessUseCase()
            .predict(sessions, freeRunning = false, zone = utc)!!
        val overlay = rasterPredictionSegments(prediction, rows.last().date, utc, spanHours = 48)
        val withPredictions = rows.dropLast(1) + rows.last().copy(segments = rows.last().segments + overlay)

        assertEquals(1, distinctRecordedSessionCount(withPredictions))
        assertEquals(2, overlay.size)
    }

    @Test
    fun tableDeduplicatesRecordedSessionsAndSeparatesPredictions() {
        val night = session(
            LocalDateTime.of(2026, 1, 9, 23, 0),
            LocalDateTime.of(2026, 1, 10, 7, 0)
        )
        val sessions = listOf(night)
        val rows = rasterRows(sessions, utc, spanHours = 48, rowCount = 14, anchorDate = LocalDate.of(2026, 1, 10))
        val prediction = dev.vic41148.somn.core.domain.usecase.TwoProcessAlertnessUseCase()
            .predict(sessions, freeRunning = false, zone = utc)!!
        val overlay = rasterPredictionSegments(prediction, rows.last().date, utc, spanHours = 48)
        val withPredictions = rows.dropLast(1) + rows.last().copy(segments = rows.last().segments + overlay)

        val recorded = rasterTableRecordedSessions(withPredictions, sessions)
        val predicted = rasterTablePredictedSegments(withPredictions)

        assertEquals(listOf(night.id), recorded.map { it.id })
        assertEquals(2, predicted.size)
        assertTrue(predicted.all { it.second.kind == RasterKind.PREDICTED_SLEEP || it.second.kind == RasterKind.PREDICTED_SIESTA })
    }

    @Test
    fun axisLabelsMatch24hAnd48hSpans() {
        assertEquals(listOf("00", "06", "12", "18", "00"), rasterAxisLabels(24))
        assertEquals(listOf("00", "12", "00", "12", "00"), rasterAxisLabels(48))
    }
}
