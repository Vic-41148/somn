package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Which calendar day a night of sleep belongs to: the day you woke up.
 *
 * A session is dated by the local date of [SleepSession.endTimeMillis], not its start.
 * Sleep that begins 11:48 PM Sunday and ends 5:33 AM Monday is Monday's sleep, the same
 * rule Fitbit (`dateOfSleep` = the date the log ended) and Garmin (wake day) use, and the
 * way people read a week chart ("did I sleep Monday morning?"). Bucketing by start date
 * leaves the current day empty every morning, and collides two sessions onto one day
 * whenever a bedtime lands just before midnight on one night and just after on the next
 * (issue #143).
 *
 * Pure functions, no Android types, so the rule is unit-tested in one place and shared by
 * the in-app Weekly Rhythm card and the Rhythm widget.
 */

/**
 * Local date this session ended on, in [zone]. Falls back to the start time when the end
 * was never recorded (a defensive case, completed sessions always carry an end time).
 * Derived with zone rules, never by adding 24h, so DST days stay correct.
 */
fun SleepSession.wakeDay(zone: ZoneId = ZoneId.systemDefault()): LocalDate {
    val anchor = if (endTimeMillis > 0L) endTimeMillis else startTimeMillis
    return Instant.ofEpochMilli(anchor).atZone(zone).toLocalDate()
}

/**
 * The one session that represents each wake day: completed primary nights only
 * ([countsAsPrimaryNight]: MAIN_SLEEP, DIARY and SHIFT count; naps and commute
 * sessions never stand in for a night), and when a day holds several primary sleeps
 * (a night split by a long wake, or two short sleeps ending the same day) the longest
 * wins, ties broken by the later end. This is Fitbit's
 * "main sleep = longest" rule, and unlike "latest start wins" it cannot let a short
 * early-morning fragment or a late session displace the real night.
 * [excludeSinceMillis] is the Rest Mode boundary: sessions starting on/after it are
 * sick nights and leave every wake-day baseline.
 */
fun mainSleepByWakeDay(
    sessions: List<SleepSession>,
    zone: ZoneId = ZoneId.systemDefault(),
    excludeSinceMillis: Long? = null
): Map<LocalDate, SleepSession> {
    val longestFirst = compareBy<SleepSession> { it.sleepDurationMinutes }
        .thenBy { it.endTimeMillis }
    return sessions
        .filter {
            it.isCompleted && it.countsAsPrimaryNight() &&
                (excludeSinceMillis == null || it.startTimeMillis < excludeSinceMillis)
        }
        .groupBy { it.wakeDay(zone) }
        .mapValues { (_, daySessions) -> daySessions.maxWithOrNull(longestFirst)!! }
}

/**
 * Weekly Rhythm rows: [days] consecutive days oldest to newest, ending at [today], each
 * paired with that wake day's main sleep or null. After waking, today's slot holds last
 * night's sleep.
 */
fun weeklyRhythm(
    sessions: List<SleepSession>,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
    days: Int = 7,
    excludeSinceMillis: Long? = null
): List<Pair<LocalDate, SleepSession?>> {
    val byDay = mainSleepByWakeDay(sessions, zone, excludeSinceMillis)
    return (days - 1 downTo 0).map { ago ->
        val day = today.minusDays(ago.toLong())
        day to byDay[day]
    }
}
