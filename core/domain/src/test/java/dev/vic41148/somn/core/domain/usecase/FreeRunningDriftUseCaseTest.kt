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

/**
 * 3.7 (#211): free-running sleepers drift later by (tau - 24h) every day, so a
 * fixed-clock consistency score punishes the biology itself. The drift fit must
 * recover tau from synthetic 24.5h logs, unwrap onsets across midnight, and
 * downweight alarm-interrupted nights instead of letting them bend the line.
 */
class FreeRunningDriftUseCaseTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val useCase = FreeRunningDriftUseCase()

    private fun session(
        start: LocalDateTime,
        durationMinutes: Int = 480,
        alarmUsed: Boolean = false,
        type: SessionType = SessionType.MAIN_SLEEP
    ): SleepSession {
        val startMillis = start.atZone(zone).toInstant().toEpochMilli()
        return SleepSession(
            startTimeMillis = startMillis,
            endTimeMillis = startMillis + durationMinutes * 60_000L,
            sleepDurationMinutes = durationMinutes,
            isCompleted = true,
            alarmUsed = alarmUsed,
            sessionType = type
        )
    }

    /** Onsets every [periodMinutes] starting 2026-01-01 23:00 UTC. */
    private fun freeRunningLog(
        nights: Int,
        periodMinutes: Long = 24 * 60 + 30,
        first: LocalDateTime = LocalDateTime.of(2026, 1, 1, 23, 0)
    ): List<SleepSession> =
        (0 until nights).map { index ->
            session(first.plusMinutes(periodMinutes * index))
        }

    @Test
    fun fitRecoversTauFromSynthetic245HourLog() {
        val fit = useCase.fit(freeRunningLog(14), zone)

        assertNotNull(fit)
        assertEquals(24.5, fit!!.tauHours, 0.05)
        assertEquals(30.0, fit.slopeMinutesPerDay, 1.0)
        assertEquals(14, fit.nightsUsed)
        assertTrue("residual scatter ${fit.residualStdMinutes}", fit.residualStdMinutes < 2.0)
    }

    @Test
    fun fitHandlesOnsetsWrappingPastMidnight() {
        // 24h50m period starting 22:00: onsets cross midnight on night 3 and keep
        // drifting; unwrapping must not read that as a 23h jump backwards.
        val log = freeRunningLog(
            nights = 10,
            periodMinutes = 24 * 60 + 50,
            first = LocalDateTime.of(2026, 1, 1, 22, 0)
        )

        val fit = useCase.fit(log, zone)

        assertNotNull(fit)
        assertEquals(24.0 + 50.0 / 60.0, fit!!.tauHours, 0.05)
    }

    @Test
    fun alarmNightsAreDownweightedNotFullWeight() {
        val natural = freeRunningLog(10)
        // Alarm-pinned onsets at a fixed 21:00 on the same drift dates: full weight
        // would drag the slope toward 24h; quarter weight must keep tau near 24.5.
        val alarmNights = (0 until 10).map { index ->
            session(
                LocalDateTime.of(2026, 1, 1, 21, 0).plusDays(index.toLong()),
                alarmUsed = true
            )
        }
        val weighted = useCase.fit(natural + alarmNights, zone)
        val unweighted = useCase.fit(
            natural + alarmNights.map { it.copy(alarmUsed = false) }, zone
        )

        assertNotNull(weighted)
        assertNotNull(unweighted)
        val weightedError = kotlin.math.abs(weighted!!.tauHours - 24.5)
        val unweightedError = kotlin.math.abs(unweighted!!.tauHours - 24.5)
        assertTrue(
            "weighted tau ${weighted.tauHours} must beat unweighted ${unweighted.tauHours}",
            weightedError < unweightedError
        )
        assertTrue("weighted tau ${weighted.tauHours}", weightedError < 0.2)
    }

    @Test
    fun napsDoNotFeedTheTauFit() {
        val log = freeRunningLog(6) + listOf(
            session(LocalDateTime.of(2026, 1, 3, 14, 0), durationMinutes = 60, type = SessionType.NAP)
        )

        val fit = useCase.fit(log, zone)

        assertNotNull(fit)
        assertEquals(6, fit!!.nightsUsed)
    }

    @Test
    fun fewerThanThreeUsableNightsCannotFit() {
        assertNull(useCase.fit(freeRunningLog(2), zone))
        assertNull(useCase.fit(emptyList(), zone))
    }

    @Test
    fun driftAwareConsistencyBeatsFixedClockForFreeRunner() {
        val log = freeRunningLog(14)

        val driftAware = useCase.consistencyMinutes(log, freeRunning = true, zone = zone)
        val fixedClock = useCase.consistencyMinutes(log, freeRunning = false, zone = zone)

        assertNotNull(driftAware)
        assertNotNull(fixedClock)
        assertTrue(
            "drift-aware $driftAware must be tighter than fixed $fixedClock",
            driftAware!! < fixedClock!!
        )
    }

    @Test
    fun fixedClockConsistencyIsTightForRegularSleeper() {
        val log = (0 until 7).map { index ->
            session(LocalDateTime.of(2026, 1, 1, 23, 0).plusDays(index.toLong()))
        }

        val fixedClock = useCase.consistencyMinutes(log, freeRunning = false, zone = zone)

        assertNotNull(fixedClock)
        assertEquals(0.0, fixedClock!!, 0.01)
    }
}
