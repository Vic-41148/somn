package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.DailyDebt
import dev.vic41148.somn.core.domain.model.DebtLevel
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.RecoveryPlan
import dev.vic41148.somn.core.domain.model.SleepDebt
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow

/**
 * Calculates 14-day rolling sleep debt and produces a personalised recovery plan.
 *
 * Debt model:
 *   • Positive debt = slept less than target that night
 *   • Negative debt = surplus (used to offset previously accumulated debt)
 *   • Surplus is capped per night: cannot recover more than 90 min beyond target
 *     (to avoid disrupting circadian rhythm)
 *   • Each night's capped debt decays with age at [HALF_LIFE_DAYS] (D9): a deficit
 *     from 13 days ago weighs far less than last night's, instead of the old flat
 *     14-day sum where both counted the same. The cap applies before weighting.
 *
 * Recovery plan:
 *   • Recommends sleeping an additional ≤90 min/night
 *   • Spreads recovery across minimum nights needed
 *   • Never recommends sleeping more than target + 90 min
 */
class SleepDebtUseCase {

    companion object {
        private const val WINDOW_DAYS = 14
        private const val MAX_SURPLUS_MINUTES = 90   // max recoverable per night
        private const val MAX_ADDITIONAL_PER_NIGHT = 90

        /** D9: age in days at which a night's debt contribution halves. */
        const val HALF_LIFE_DAYS = 4.0
    }

    /**
     * @param sessions   Up to 14 most recent completed sessions (oldest-first preferred).
     * @param targetSleepMinutes The user's personal sleep target in minutes.
     * @return A [SleepDebt] with breakdown and [RecoveryPlan].
     */
    fun calculate(
        sessions: List<SleepSession>,
        targetSleepMinutes: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone),
        excludeSinceMillis: Long? = null
    ): Pair<SleepDebt, RecoveryPlan> {
        val window = (0 until WINDOW_DAYS).map { daysAgo ->
            today.minusDays(daysAgo.toLong())
        }.reversed()  // oldest → newest

        // Bucket by wakeDay() so post-midnight and pre-midnight sessions on the same calendar day
        // land on their own wake days instead of colliding (F-17), matching Weekly Rhythm.
        val longestFirst = compareBy<SleepSession> { it.sleepDurationMinutes }
            .thenBy { it.endTimeMillis }
        val sessionByDate = sessions
            .filter {
                it.isCompleted && it.countsAsPrimaryNight() &&
                    (excludeSinceMillis == null || it.startTimeMillis < excludeSinceMillis)
            }
            .groupBy { it.wakeDay(zone) }
            .mapValues { (_, daySessions) -> daySessions.maxWithOrNull(longestFirst)!! }

        // Build per-day breakdown
        val dailyBreakdown = window.map { date ->
            val session = sessionByDate[date]
            DailyDebt(
                date = date,
                targetMinutes = targetSleepMinutes,
                actualMinutes = session?.sleepDurationMinutes ?: 0
            )
        }

        // Effective debt: surplus-capped per night first (cap holds before weighting),
        // then decay-weighted by age. dailyBreakdown is oldest first, so the last
        // entry is today at weight 1 and each earlier day halves every HALF_LIFE_DAYS.
        val totalDebtMinutes = dailyBreakdown.withIndex().sumOf { (index, day) ->
            if (!day.hasData) {
                0.0
            } else {
                val daysAgo = (dailyBreakdown.lastIndex - index).toDouble()
                val capped = day.debtMinutes.coerceAtLeast(-MAX_SURPLUS_MINUTES)
                capped * 0.5.pow(daysAgo / HALF_LIFE_DAYS)
            }
        }.let { kotlin.math.round(it).toInt() }

        // Trend: compare average debt of last 7 days vs prior 7 days
        val recent7 = dailyBreakdown.takeLast(7).filter { it.hasData }
        val prior7 = dailyBreakdown.take(7).filter { it.hasData }

        // F-7: a trend needs at least 2 nights on each side; one night asserts nothing.
        val trend = if (recent7.size < 2 || prior7.size < 2) {
            DebtTrend.INSUFFICIENT_DATA
        } else {
            val recentAvg = recent7.map { it.debtMinutes }.average()
            val priorAvg = prior7.map { it.debtMinutes }.average()
            when {
                recentAvg < priorAvg - 10 -> DebtTrend.IMPROVING
                recentAvg > priorAvg + 10 -> DebtTrend.WORSENING
                else -> DebtTrend.STABLE
            }
        }

        val debt = SleepDebt(
            totalDebtMinutes = totalDebtMinutes.coerceAtLeast(0),
            trend = trend,
            level = DebtLevel.from(totalDebtMinutes.coerceAtLeast(0)),
            dailyBreakdown = dailyBreakdown
        )

        val plan = buildRecoveryPlan(totalDebtMinutes, targetSleepMinutes)
        return Pair(debt, plan)
    }

    private fun buildRecoveryPlan(
        totalDebtMinutes: Int,
        targetSleepMinutes: Int
    ): RecoveryPlan {
        if (totalDebtMinutes <= 0) return RecoveryPlan.NONE

        // Monotonic capped pace: never spike tonight's extra sleep upward when debt
        // decays across a multiple of 90 (361m -> 73m, 360m -> 90m sawtooth).
        // The final night absorbs only the remainder so total recovery never overshoots.
        val additionalPerNight = min(MAX_ADDITIONAL_PER_NIGHT, totalDebtMinutes)
        val recoveryDays = ceil(totalDebtMinutes.toDouble() / additionalPerNight)
            .toInt().coerceAtLeast(1)
        val finalNightMinutes = totalDebtMinutes - additionalPerNight * (recoveryDays - 1)

        val bedtimeShift = additionalPerNight  // go to bed this many minutes earlier

        val explanation = buildExplanation(
            totalDebtMinutes, additionalPerNight, recoveryDays, targetSleepMinutes, finalNightMinutes
        )
        val russianExplanation = buildRussianExplanation(
            totalDebtMinutes, additionalPerNight, recoveryDays, targetSleepMinutes, finalNightMinutes
        )

        return RecoveryPlan(
            additionalMinutesPerNight = additionalPerNight,
            suggestedBedtimeShiftMinutes = bedtimeShift,
            estimatedRecoveryDays = recoveryDays,
            explanation = explanation,
            russianExplanation = russianExplanation
        )
    }

    private fun buildExplanation(
        debtMinutes: Int,
        additionalMinutes: Int,
        recoveryDays: Int,
        targetMinutes: Int,
        finalNightMinutes: Int = additionalMinutes
    ): String {
        val debtH = debtMinutes / 60
        val debtM = debtMinutes % 60
        val debtStr = durationText(debtH, debtM)

        val addH = additionalMinutes / 60
        val addM = additionalMinutes % 60
        val addStr = durationText(addH, addM)

        val targetH = targetMinutes / 60
        val targetM = targetMinutes % 60
        val newTargetMinutes = targetMinutes + additionalMinutes
        val newTargetH = newTargetMinutes / 60
        val newTargetM = newTargetMinutes % 60

        val finalStr = durationText(finalNightMinutes / 60, finalNightMinutes % 60)
        val finalNote = if (recoveryDays > 1 && finalNightMinutes != additionalMinutes) {
            " The final night needs only $finalStr extra."
        } else {
            ""
        }
        return "You've built up $debtStr of sleep debt over the last 14 days, weighted toward recent nights. " +
            "Try sleeping $addStr extra per night (aiming for ${newTargetH}h ${newTargetM}m instead of " +
            "${targetH}h ${targetM}m) for about $recoveryDays night${if (recoveryDays > 1) "s" else ""} " +
            "to fully recover. Go to bed $addStr earlier than usual.$finalNote"
    }

    private fun buildRussianExplanation(
        debtMinutes: Int,
        additionalMinutes: Int,
        recoveryDays: Int,
        targetMinutes: Int,
        finalNightMinutes: Int = additionalMinutes
    ): String {
        val debt = russianDuration(debtMinutes)
        val extra = russianDuration(additionalMinutes)
        val newTarget = targetMinutes + additionalMinutes
        val finalNote = if (recoveryDays > 1 && finalNightMinutes != additionalMinutes) {
            " В последнюю ночь понадобится только ${russianDuration(finalNightMinutes)} дополнительно."
        } else {
            ""
        }
        return "За последние 14 дней (недавние ночи весят больше) накопился дефицит сна $debt. Добавьте $extra сна каждую ночь. " +
            "Цель: ${newTarget / 60} ч ${newTarget % 60} мин вместо ${targetMinutes / 60} ч " +
            "${targetMinutes % 60} мин — примерно за ${russianNights(recoveryDays)} дефицит закроется. " +
            "Ложитесь на $extra раньше обычного.$finalNote"
    }

    private fun durationText(hours: Int, minutes: Int): String =
        if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"

    private fun russianDuration(minutes: Int): String = "${minutes / 60} ч ${minutes % 60} мин"

    private fun russianNights(n: Int): String = when {
        n % 10 == 1 && n % 100 != 11 -> "$n ночь"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "$n ночи"
        else -> "$n ночей"
    }
}
