package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.SleepDebt
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shared morning-vs-evening cutoff used by both Home and MorningBriefingWidget. */
fun isMorningBriefingHour(hour: Int): Boolean = hour in 4..16

private const val MAX_INERTIA_AGE_MILLIS = 24L * 60 * 60 * 1000L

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
    /** Coach v2: expected post-wake grogginess length in minutes, when known. */
    grogginessMinutes: Int? = null,
    /** Coach v2: chronotype midpoint in minutes-of-day, when assessed. */
    chronotypeMidpointMinutes: Int? = null,
    /** 4.14: Two-Process model prediction backing focus/siesta windows when present. */
    twoProcessPrediction: TwoProcessPrediction? = null,
    zone: ZoneId = ZoneId.systemDefault(),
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
                // Existing RU phrase for insufficient data (seasonal_insufficient).
                DebtTrend.INSUFFICIENT_DATA -> "недостаточно данных"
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
        // Coach v2 (F21): labelled windows, each traceable to a displayed input
        // (last night's score tier / assessed chronotype midpoint).
        val grogginess = grogginessSentence(grogginessMinutes, russian)
        val fourth = if (grogginess != null) "$third $grogginess" else third
        val focus = if (twoProcessPrediction != null) {
            twoProcessWindowSentence(twoProcessPrediction, zone, russian)
        } else {
            focusWindowSentence(chronotypeMidpointMinutes, russian)
        }
        val fifth = if (focus != null) "$fourth $focus" else fourth
        return if (cycleCoaching != null) "$fifth $cycleCoaching" else fifth
    } else {
        val parts = mutableListOf<String>()
        when (readiness.zone) {
            ReadinessZone.REST -> parts.add(if (russian) "День потребовал много сил. Берегите сегодняшний сон." else "Today took its toll. Protect tonight.")
            else -> parts.add(if (russian) "Завершите день спокойно." else "Close out the day well.")
        }
        if (recoveryMinutesHint != null && recoveryMinutesHint > 0) {
            parts.add(
                if (russian) {
                    "Поспите на ${russianMinutesAccusative(recoveryMinutesHint)} дольше, чтобы придерживаться плана восстановления."
                } else {
                    "About $recoveryMinutesHint extra minutes would keep the debt plan on track."
                }
            )
        } else {
            parts.add(if (russian) "Постоянное время отхода ко сну важнее идеального." else "A consistent bedtime matters more than a perfect one.")
        }
        parts.joinToString(" ")
    }
}

/**
 * Coach v2 grogginess window from last night's score tier. Diary nights return
 * null (D13): their duration-only sub-score says nothing about inertia. Poor
 * nights groggier for longer; a good night still gets an honest half hour.
 */
fun inertiaWindowMinutes(
    lastSession: dev.vic41148.somn.core.domain.model.SleepSession?,
    nowMillis: Long? = null
): Int? {
    val session = lastSession ?: return null
    if (!session.isCompleted) return null
    if (session.sessionType == dev.vic41148.somn.core.domain.model.SessionType.DIARY) return null
    if (nowMillis != null) {
        val wakeMillis = if (session.endTimeMillis > 0L) session.endTimeMillis else session.startTimeMillis
        if (nowMillis - wakeMillis > MAX_INERTIA_AGE_MILLIS) return null
    }
    return when {
        session.sleepScore < 50 -> 60
        session.sleepScore < 70 -> 45
        else -> 30
    }
}

private fun russianMinutesAccusative(n: Int): String = when {
    n % 10 == 1 && n % 100 != 11 -> "$n минуту"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "$n минуты"
    else -> "$n минут"
}

private fun grogginessSentence(minutes: Int?, russian: Boolean): String? {
    if (minutes == null || minutes <= 0) return null
    return if (russian) {
        "Окно вялости: около первых $minutes минут после пробуждения возможна " +
            "заторможенность; свет и движение помогают её преодолеть."
    } else {
        "Grogginess window: expect reduced sharpness for about the first " +
            "$minutes minutes after waking; light and movement help it pass."
    }
}

private fun twoProcessWindowSentence(
    prediction: TwoProcessPrediction,
    zone: ZoneId,
    russian: Boolean
): String {
    val fmt = DateTimeFormatter.ofPattern("HH:mm")
    fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(fmt)
    val focusStart = clock(prediction.morningPeakWindow.startMillis)
    val focusEnd = clock(prediction.morningPeakWindow.endMillis)
    val siestaStart = clock(prediction.siestaDipWindow.startMillis)
    val siestaEnd = clock(prediction.siestaDipWindow.endMillis)
    return if (russian) {
        "Оценка по двухпроцессной модели: фокус около $focusStart–$focusEnd, окно для сиесты около $siestaStart–$siestaEnd."
    } else {
        "Model estimate: focus window around $focusStart-$focusEnd, siesta dip around $siestaStart-$siestaEnd."
    }
}

/**
 * Peak-focus window ~2-4h after natural wake (~6-8h after the sleep midpoint),
 * wrapping past midnight. For an average 03:30 sleep midpoint this lands on
 * 09:30-11:30.
 */
private fun focusWindowSentence(midpointMinutes: Int?, russian: Boolean): String? {
    if (midpointMinutes == null) return null
    val start = (midpointMinutes + 360).mod(1440)
    val end = (midpointMinutes + 480).mod(1440)
    fun clock(minutes: Int): String = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)
    return if (russian) {
        "Окно высокой концентрации: около ${clock(start)}–${clock(end)} " +
            "по вашему хронотипу."
    } else {
        "Focus window: around ${clock(start)}-${clock(end)}, based on your " +
            "chronotype midpoint."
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
        activity.priorDaySteps >= 5_000 -> if (russian) "Вчерашняя активность помогла вам восстановиться." else "Yesterday's movement feeds today's outlook."
        else -> if (russian) "Вчера было мало движения. Небольшая прогулка поможет сегодня." else "Yesterday was quiet. A short walk pays back tonight."
    }
}
