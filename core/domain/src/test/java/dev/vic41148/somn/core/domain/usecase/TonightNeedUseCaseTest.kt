package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * 4.12 F14: tonight's target = personal need + debt plan - nap credit -
 * oversleep risk, clamped to a sane 6.5h-9.5h band. Naps logged today reduce
 * tonight's need; oversleep last night trims it too. Labelled estimate only.
 */
class TonightNeedUseCaseTest {

    private val useCase = TonightNeedUseCase()
    private val zone: ZoneId = ZoneId.of("UTC")
    private val nowMillis = 1_767_888_000_000L // 2026-01-09T20:00:00Z

    private fun nap(startMillis: Long, durationMinutes: Int): SleepSession = SleepSession(
        startTimeMillis = startMillis,
        endTimeMillis = startMillis + durationMinutes * 60_000L,
        sleepDurationMinutes = durationMinutes,
        isCompleted = true,
        sessionType = SessionType.NAP
    )

    private fun mainNight(startMillis: Long, oversleep: Boolean): SleepSession = SleepSession(
        startTimeMillis = startMillis,
        endTimeMillis = startMillis + 480 * 60_000L,
        sleepDurationMinutes = 480,
        isCompleted = true,
        sessionType = SessionType.MAIN_SLEEP,
        isOversleep = oversleep
    )

    @Test
    fun plainTargetPassesThrough() {
        val need = useCase.compute(personalNeedMinutes = 480)

        assertEquals(480, need.targetMinutes)
        assertEquals(480, need.personalNeedMinutes)
        assertEquals(0, need.debtPlanExtraMinutes)
        assertEquals(0, need.napCreditMinutes)
    }

    @Test
    fun debtPlanAddsMinutes() {
        val need = useCase.compute(personalNeedMinutes = 480, debtPlanExtraMinutes = 45)

        assertEquals(525, need.targetMinutes)
    }

    @Test
    fun napCreditAndOversleepRiskSubtract() {
        val need = useCase.compute(
            personalNeedMinutes = 480,
            napCreditMinutes = 40,
            oversleepRiskMinutes = 20
        )

        assertEquals(420, need.targetMinutes)
    }

    @Test
    fun resultClampsToBand() {
        assertEquals(390, useCase.compute(personalNeedMinutes = 300).targetMinutes)
        assertEquals(
            570,
            useCase.compute(personalNeedMinutes = 540, debtPlanExtraMinutes = 90).targetMinutes
        )
        assertEquals(
            390,
            useCase.compute(
                personalNeedMinutes = 480,
                napCreditMinutes = 60,
                oversleepRiskMinutes = 60
            ).targetMinutes
        )
    }

    @Test
    fun todaysNapsEarnCappedCredit() {
        val morningNap = nap(nowMillis - 6 * 60 * 60 * 1000L, 45)
        val yesterdayNap = nap(nowMillis - 26 * 60 * 60 * 1000L, 45)
        val longNap = nap(nowMillis - 3 * 60 * 60 * 1000L, 120)

        assertEquals(45, useCase.napCreditMinutes(listOf(morningNap, yesterdayNap), nowMillis, zone))
        // Credit caps at 60 however long the nap ran.
        assertEquals(60, useCase.napCreditMinutes(listOf(longNap), nowMillis, zone))
    }

    @Test
    fun oversleepLastNightAddsRisk() {
        val overslept = mainNight(nowMillis - 54 * 60 * 60 * 1000L, oversleep = true)
        val normal = mainNight(nowMillis - 30 * 60 * 60 * 1000L, oversleep = false)

        assertTrue(useCase.oversleepRiskMinutes(listOf(overslept)) > 0)
        assertEquals(0, useCase.oversleepRiskMinutes(listOf(normal)))
        // Older oversleep does not leak into tonight once a normal night follows.
        assertEquals(0, useCase.oversleepRiskMinutes(listOf(overslept, normal)))
    }

    @Test
    fun tonightNeedCombinesAllInputs() {
        val sessions = listOf(
            mainNight(nowMillis - 14 * 60 * 60 * 1000L, oversleep = false),
            nap(nowMillis - 5 * 60 * 60 * 1000L, 30)
        )

        val need = useCase.tonightNeed(
            sessions = sessions,
            personalNeedMinutes = 480,
            debtPlanExtraMinutes = 30,
            nowMillis = nowMillis,
            zone = zone
        )

        assertEquals(480, need.targetMinutes) // 480 + 30 - 30 nap credit
        assertEquals(30, need.napCreditMinutes)
    }
}
