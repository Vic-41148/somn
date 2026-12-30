package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.ZoneId

/**
 * 4.12 F14: tonight's sleep target estimate.
 *
 * personalNeed + debt-plan extra - today's nap credit - oversleep risk,
 * clamped to [MIN_MINUTES]..[MAX_MINUTES] (6.5h-9.5h) so no combination of
 * inputs can demand an absurd night. Always an estimate to display next to
 * its inputs, never a prescription: the breakdown fields stay on the result
 * so the UI can show its working.
 */
data class TonightNeed(
    val targetMinutes: Int,
    val personalNeedMinutes: Int,
    val debtPlanExtraMinutes: Int,
    val napCreditMinutes: Int,
    val oversleepRiskMinutes: Int,
    val lutealExtraMinutes: Int = 0,
    val wasClamped: Boolean = false
)

class TonightNeedUseCase {

    fun compute(
        personalNeedMinutes: Int,
        debtPlanExtraMinutes: Int = 0,
        napCreditMinutes: Int = 0,
        oversleepRiskMinutes: Int = 0,
        lutealExtraMinutes: Int = 0
    ): TonightNeed {
        val luteal = lutealExtraMinutes.coerceAtLeast(0)
        val nap = napCreditMinutes.coerceAtLeast(0)
        val oversleep = oversleepRiskMinutes.coerceAtLeast(0)
        val raw = personalNeedMinutes + debtPlanExtraMinutes + luteal - nap - oversleep
        val minBound = minOf(MIN_MINUTES, personalNeedMinutes)
        val maxBound = maxOf(MAX_MINUTES, personalNeedMinutes)
        val clamped = raw.coerceIn(minBound, maxBound)
        return TonightNeed(
            targetMinutes = clamped,
            personalNeedMinutes = personalNeedMinutes,
            debtPlanExtraMinutes = debtPlanExtraMinutes,
            napCreditMinutes = nap,
            oversleepRiskMinutes = oversleep,
            lutealExtraMinutes = luteal,
            wasClamped = clamped != raw
        )
    }

    /** Nap minutes logged today (wake-day bucketed), credited up to the cap. */
    fun napCreditMinutes(
        sessions: List<SleepSession>,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Int {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val total = sessions
            .filter {
                it.isCompleted &&
                    (it.sessionType == SessionType.NAP || it.sessionType == SessionType.COMMUTE) &&
                    it.wakeDay(zone) == today
            }
            .sumOf { it.sleepDurationMinutes }
        return total.coerceIn(0, MAX_NAP_CREDIT_MINUTES)
    }

    /** Minutes trimmed only when the most recent primary night ended today and overslept. */
    fun oversleepRiskMinutes(
        sessions: List<SleepSession>,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Int {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val lastMain = sessions
            .filter { it.isCompleted && it.countsAsPrimaryNight() }
            .maxByOrNull { if (it.endTimeMillis > 0L) it.endTimeMillis else it.startTimeMillis }
        return if (lastMain?.isOversleep == true && lastMain.wakeDay(zone) == today) {
            OVERSLEEP_RISK_MINUTES
        } else {
            0
        }
    }

    fun tonightNeed(
        sessions: List<SleepSession>,
        personalNeedMinutes: Int,
        debtPlanExtraMinutes: Int,
        lutealExtraMinutes: Int = 0,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): TonightNeed = compute(
        personalNeedMinutes = personalNeedMinutes,
        debtPlanExtraMinutes = debtPlanExtraMinutes,
        napCreditMinutes = napCreditMinutes(sessions, nowMillis, zone),
        oversleepRiskMinutes = oversleepRiskMinutes(sessions, nowMillis, zone),
        lutealExtraMinutes = lutealExtraMinutes
    )

    companion object {
        const val MIN_MINUTES = 390 // 6.5h
        const val MAX_MINUTES = 570 // 9.5h
        const val MAX_NAP_CREDIT_MINUTES = 60
        const val OVERSLEEP_RISK_MINUTES = 20
    }
}
