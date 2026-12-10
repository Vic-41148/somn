package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.SleepDebt
import java.util.Locale

/**
 * Daily Outlook sentence engine, WHOOP-Daily-Outlook voice, zero LLM. One short
 * template-built paragraph, different morning vs evening, from numbers already in the
 * DB. Pure function so the copy variants stay unit-tested.
 *
 * Copy guardrails (orthosomnia row): trend framing over nightly judgment, never a
 * verdict on the person, "perfection is not the goal" tone. Never blank, every
 * null combination falls back to a generic line rather than crashing or emptying
 * the widget.
 */
fun buildOutlook(
    readiness: ReadinessResult?,
    debt: SleepDebt?,
    /** Strongest settled correlation insight, or null when the engine has none yet. */
    correlationInsight: String?,
    /** Extra sleep minutes/night from the debt recovery plan, when one exists. */
    recoveryMinutesHint: Int? = null,
    isMorning: Boolean = true,
    /** Rest Mode: the math stays honest, the voice switches to recovery framing. */
    restMode: Boolean = false,
    /** R5 luteal coaching sentence, appended when the cycle is in its luteal window. */
    cycleCoaching: String? = null,
    /** R6: prior-day movement, adds an activity sentence in the morning when present. */
    activity: ActivityDeviation? = null,
    locale: Locale = Locale.ENGLISH
): String {
    val russian = locale.language == "ru"
    if (readiness == null) {
        return if (isMorning) {
            if (russian) "Отследите сон сегодня ночью, и завтра появится план." else "Track tonight and tomorrow starts with a plan."
        } else if (russian) "Начните готовиться ко сну пораньше, чтобы утро было лучше." else "Wind down early tonight for a better morning."
    }
    if (restMode && isMorning) {
        return if (russian) "Включён режим отдыха. Сегодня важен только отдых. Ночи, записанные сейчас, не изменят серию и базовые показатели."
        else "Rest Mode is on. Only rest counts today. Nights logged now will not move the streak or baselines."
    }
    val debtWord = when {
        debt == null -> null
        debt.totalDebtMinutes < 30 -> if (russian) "нет дефицита сна" else "no sleep debt"
        russian -> {
            val hours = debt.totalDebtMinutes / 60
            val minutes = debt.totalDebtMinutes % 60
            val duration = if (hours > 0) "$hours ч $minutes мин" else "$minutes мин"
            val trend = when (debt.trend) {
                DebtTrend.IMPROVING -> "снижается"
                DebtTrend.STABLE -> "стабилен"
                DebtTrend.WORSENING -> "растёт"
            }
            "дефицит сна $duration ($trend)"
        }
        else -> "${formatDurationShort(debt.totalDebtMinutes)} of sleep debt (${debt.trend.displayName.lowercase()})"
    }
    return if (isMorning) {
        val lead = when (readiness.zone) {
            ReadinessZone.READY -> if (russian) "Сегодня вы готовы" else "You are primed today"
            ReadinessZone.STEADY -> if (russian) "Впереди стабильный день" else "A steady day ahead"
            ReadinessZone.REST -> if (russian) "День восстановления" else "Recovery day"
        }
        val advice = when (readiness.zone) {
            ReadinessZone.READY -> if (russian) "можно взять хороший темп." else "a good day to push."
            ReadinessZone.STEADY -> if (russian) "обычная нагрузка подойдёт." else "normal load is fine."
            ReadinessZone.REST -> if (russian) "снизьте нагрузку." else "keep it light."
        }
        val first = buildString {
            append(lead)
            if (debtWord != null) append(if (russian) " · $debtWord" else " with $debtWord")
            append(": $advice")
        }
        val second = if (correlationInsight != null) "$first $correlationInsight" else first
        val activitySentence = activitySentence(activity, russian)
        val third = if (activitySentence != null) "$second $activitySentence" else second
        return if (cycleCoaching != null) "$third $cycleCoaching" else third
    } else {
        val parts = mutableListOf<String>()
        when (readiness.zone) {
            ReadinessZone.REST -> parts.add(if (russian) "День потребовал много сил. Берегите сегодняшний сон." else "Today took its toll. Protect tonight.")
            else -> parts.add(if (russian) "Завершите день спокойно." else "Close out the day well.")
        }
        if (recoveryMinutesHint != null && recoveryMinutesHint > 0) {
            parts.add(if (russian) "Дополнительные $recoveryMinutesHint минут сна помогут придерживаться плана восстановления." else "About $recoveryMinutesHint extra minutes would keep the debt plan on track.")
        } else {
            parts.add(if (russian) "Постоянное время отхода ко сну важнее идеального." else "A consistent bedtime matters more than a perfect one.")
        }
        parts.joinToString(" ")
    }
}

/**
 * R6 morning-only activity copy. Movement framing, never a verdict on the person,
 * a quiet yesterday gets a nudge ("a short walk"), a busy one gets a "backs readiness".
 */
private fun activitySentence(activity: ActivityDeviation?, russian: Boolean): String? {
    if (activity == null || activity.priorDaySteps == null) return null
    return when {
        activity.priorDaySteps >= 10_000 -> if (russian) "Вчерашняя активность поддерживает готовность. Продолжайте в том же темпе." else "Yesterday's movement backs readiness. Keep the pace."
        activity.priorDaySteps >= 5_000 -> if (russian) "Вчерашняя активность помогает сегодняшнему состоянию." else "Yesterday's movement feeds today's outlook."
        else -> if (russian) "Вчера было мало движения. Небольшая прогулка поможет сегодня." else "Yesterday was quiet. A short walk pays back tonight."
    }
}
