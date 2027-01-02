package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class TwoProcessAlertnessUseCaseTest {

    private val utc: ZoneId = ZoneId.of("UTC")
    private val useCase = TwoProcessAlertnessUseCase()

    private fun sleepSession(
        day: Int,
        startHour: Int,
        endHour: Int,
        alarmUsed: Boolean = false,
        id: Long = day.toLong(),
        startMinute: Int = 0,
        endMinute: Int = 0
    ): SleepSession {
        val startDay = if (startHour > endHour) day - 1 else day
        val start = LocalDateTime.of(2026, 2, startDay, startHour, startMinute).atZone(utc).toInstant().toEpochMilli()
        val end = LocalDateTime.of(2026, 2, day, endHour, endMinute).atZone(utc).toInstant().toEpochMilli()
        return SleepSession(
            id = id,
            startTimeMillis = start,
            endTimeMillis = end,
            sleepDurationMinutes = ((end - start) / 60_000L).toInt(),
            isCompleted = true,
            alarmUsed = alarmUsed,
            sessionType = SessionType.MAIN_SLEEP
        )
    }

    @Test
    fun `homeostatic alertness decreases monotonically with hours since wake`() {
        var prev = useCase.homeostaticAlertness(0.0)
        for (h in 1..24) {
            val cur = useCase.homeostaticAlertness(h.toDouble())
            assertTrue("expected H($h)=$cur < H(${h - 1})=$prev", cur < prev)
            prev = cur
        }
    }

    @Test
    fun `circadian alertness shows morning peak midday siesta dip and evening peak`() {
        val morningPeak = (10..45).maxOf { useCase.circadianAlertness(it / 10.0) }
        val siestaDip = (55..95).minOf { useCase.circadianAlertness(it / 10.0) }
        val eveningPeak = (95..140).maxOf { useCase.circadianAlertness(it / 10.0) }

        assertTrue("expected morning peak > siesta dip", morningPeak > siestaDip)
        assertTrue("expected evening peak > siesta dip", eveningPeak > siestaDip)
    }

    @Test
    fun `predict returns null when no usable completed sessions exist`() {
        assertNull(useCase.predict(emptyList(), zone = utc))
    }

    @Test
    fun `natural wake is preferred over alarm-cut wake as Phase 0 anchor`() {
        val natural = sleepSession(day = 10, startHour = 23, endHour = 7, alarmUsed = false)
        val alarmCut = sleepSession(day = 11, startHour = 23, endHour = 5, alarmUsed = true)

        val pred = useCase.predict(listOf(natural, alarmCut), freeRunning = false, zone = utc)

        assertNotNull(pred)
        assertEquals(natural.endTimeMillis, pred!!.anchorWakeMillis)
        assertEquals(24.0, pred.tauHours, 0.001)
        assertTrue(pred.isModelEstimate)
    }

    @Test
    fun `free-running tau greater than 24h scales predicted bedtime later`() {
        // +60 min drift per day -> tau ≈ 25.0 h
        val drifting = listOf(
            sleepSession(day = 5, startHour = 22, endHour = 6, id = 1),
            sleepSession(day = 6, startHour = 23, endHour = 7, id = 2),
            sleepSession(day = 7, startHour = 0, endHour = 8, id = 3),
            sleepSession(day = 8, startHour = 1, endHour = 9, id = 4)
        )
        // Fix day=7 startHour=0 to stay on Feb 7 (same day as end).
        val fixed = drifting.mapIndexed { idx, s ->
            when (idx) {
                2 -> sleepSession(day = 7, startHour = 0, endHour = 8, id = 3).let {
                    val start = LocalDateTime.of(2026, 2, 7, 0, 0).atZone(utc).toInstant().toEpochMilli()
                    val end = LocalDateTime.of(2026, 2, 7, 8, 0).atZone(utc).toInstant().toEpochMilli()
                    s.copy(startTimeMillis = start, endTimeMillis = end, sleepDurationMinutes = 480)
                }
                3 -> {
                    val start = LocalDateTime.of(2026, 2, 8, 1, 0).atZone(utc).toInstant().toEpochMilli()
                    val end = LocalDateTime.of(2026, 2, 8, 9, 0).atZone(utc).toInstant().toEpochMilli()
                    s.copy(startTimeMillis = start, endTimeMillis = end, sleepDurationMinutes = 480)
                }
                else -> s
            }
        }

        val fixed24 = useCase.predict(fixed, freeRunning = false, zone = utc)!!
        val freeRun = useCase.predict(fixed, freeRunning = true, zone = utc)!!

        assertTrue("expected tau > 24.5, got ${freeRun.tauHours}", freeRun.tauHours > 24.5)
        assertTrue(freeRun.predictedBedtimeWindow.startMillis > fixed24.predictedBedtimeWindow.startMillis)
    }

    @Test
    fun `AlertnessCheckInCodec round-trips clamps rating and caps at MAX_ENTRIES`() {
        val entries = (1..70).map { i -> AlertnessCheckIn(i * 1000L, rating = if (i == 70) 9 else 3) }
        val encoded = AlertnessCheckInCodec.encode(entries)
        val decoded = AlertnessCheckInCodec.decode(encoded)

        assertEquals(AlertnessCheckInCodec.MAX_ENTRIES, decoded.size)
        assertEquals(5, decoded.last().rating)
        assertEquals(70_000L, decoded.last().timestampMillis)
        assertEquals(11_000L, decoded.first().timestampMillis)
    }

    @Test
    fun `predict returns null when anchor wake exceeds maxAnchorAgeHours`() {
        val session = sleepSession(day = 10, startHour = 23, endHour = 7, alarmUsed = false)
        assertNotNull(
            useCase.predict(
                listOf(session), zone = utc,
                nowMillis = session.endTimeMillis + 12 * 3_600_000L, maxAnchorAgeHours = 36
            )
        )
        assertNull(
            useCase.predict(
                listOf(session), zone = utc,
                nowMillis = session.endTimeMillis + 37 * 3_600_000L, maxAnchorAgeHours = 36
            )
        )
    }

    @Test
    fun `sleep debt and short sleep shift predicted bedtime earlier`() {
        val rested = sleepSession(day = 10, startHour = 23, endHour = 7, alarmUsed = false)
        val short = sleepSession(day = 10, startHour = 3, endHour = 7, alarmUsed = false)
        val restedPred = useCase.predict(listOf(rested), zone = utc, targetSleepMinutes = 480, sleepDebtMinutes = 0)!!
        val tiredPred = useCase.predict(listOf(short), zone = utc, targetSleepMinutes = 480, sleepDebtMinutes = 300)!!

        assertTrue(tiredPred.predictedBedtimeWindow.startMillis < restedPred.predictedBedtimeWindow.startMillis)
    }

    @Test
    fun `spring forward DST projects predicted windows by wall clock time`() {
        val ny = ZoneId.of("America/New_York")
        // Wake 2026-03-07 07:00 EST; +15.5h -> 22:30 EST; +24h curve end -> 2026-03-08 07:00 EDT (wall clock 07:00, not 08:00).
        val start = LocalDateTime.of(2026, 3, 6, 23, 0).atZone(ny).toInstant().toEpochMilli()
        val end = LocalDateTime.of(2026, 3, 7, 7, 0).atZone(ny).toInstant().toEpochMilli()
        val session = SleepSession(
            id = 1L, startTimeMillis = start, endTimeMillis = end,
            sleepDurationMinutes = 480, isCompleted = true, alarmUsed = false
        )
        val pred = useCase.predict(listOf(session), zone = ny)!!
        val lastPointLocal = java.time.Instant.ofEpochMilli(pred.curve.last().timestampMillis).atZone(ny)
        assertEquals(7, lastPointLocal.hour)
        assertEquals(0, lastPointLocal.minute)
    }
}
