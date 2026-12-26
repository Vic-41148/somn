package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.ZoneId

/**
 * 3.7 (#211): intrinsic-period fit for free-running sleepers.
 *
 * A free-running sleeper's circadian day runs long (tau > 24h), so bedtime
 * drifts later every day and any fixed-clock consistency metric reads that
 * drift as irregularity. This fits a weighted linear drift over recent main
 * sleep onsets - unwrapping clock times across midnight - and reports tau
 * plus the residual scatter around the drift line, which is the honest
 * consistency number for a drifting schedule.
 */
data class DriftFit(
    /** Estimated intrinsic period in hours (24 + slope/60). */
    val tauHours: Double,
    /** Minutes of onset drift per day. */
    val slopeMinutesPerDay: Double,
    /** Weighted standard deviation of onsets around the fitted drift line. */
    val residualStdMinutes: Double,
    /** Main-sleep nights that fed the fit. */
    val nightsUsed: Int
)

class FreeRunningDriftUseCase {

    /**
     * Weighted least-squares fit of unwrapped onset minutes against calendar
     * day. Alarm-interrupted nights carry [ALARM_WEIGHT] so a pinned-by-alarm
     * onset bends the line a quarter as much as a natural one. Needs at least
     * [MIN_NIGHTS] usable blocks (completed MAIN_SLEEP/DIARY, at least
     * [MIN_DURATION_MINUTES] long); null when the fit is meaningless.
     */
    fun fit(
        sessions: List<SleepSession>,
        zone: ZoneId = ZoneId.systemDefault()
    ): DriftFit? {
        val points = usableOnsets(sessions, zone)
        if (points.size < MIN_NIGHTS) return null

        val weightSum = points.sumOf { it.weight }
        val meanX = points.sumOf { it.weight * it.dayOffset } / weightSum
        val meanY = points.sumOf { it.weight * it.unwrappedMinutes } / weightSum
        var numerator = 0.0
        var denominator = 0.0
        for (point in points) {
            val dx = point.dayOffset - meanX
            numerator += point.weight * dx * (point.unwrappedMinutes - meanY)
            denominator += point.weight * dx * dx
        }
        if (denominator == 0.0) return null
        val slope = numerator / denominator
        val intercept = meanY - slope * meanX
        val residualStd = kotlin.math.sqrt(
            points.sumOf { point ->
                val residual = point.unwrappedMinutes - (intercept + slope * point.dayOffset)
                point.weight * residual * residual
            } / weightSum
        )
        return DriftFit(
            tauHours = 24.0 + slope / 60.0,
            slopeMinutesPerDay = slope,
            residualStdMinutes = residualStd,
            nightsUsed = points.size
        )
    }

    /**
     * Consistency in minutes: residual scatter around the fitted drift line for
     * free-running schedules, midnight-aware clock-time scatter otherwise.
     * Null when there is too little data to score either way.
     */
    fun consistencyMinutes(
        sessions: List<SleepSession>,
        freeRunning: Boolean,
        zone: ZoneId = ZoneId.systemDefault()
    ): Double? {
        if (freeRunning) return fit(sessions, zone)?.residualStdMinutes
        val onsets = usableOnsets(sessions, zone).map { it.minuteOfDay }
        if (onsets.size < MIN_NIGHTS) return null
        return circularStdevMinutes(onsets).toDouble()
    }

    private data class OnsetPoint(
        val dayOffset: Double,
        val minuteOfDay: Int,
        val unwrappedMinutes: Double,
        val weight: Double
    )

    private fun usableOnsets(
        sessions: List<SleepSession>,
        zone: ZoneId
    ): List<OnsetPoint> {
        // Diary onsets are self-reported bedtimes (4.8): valid drift signal for
        // free-runners who often log by tapping, unlike sensor baselines.
        val usable = sessions
            .filter {
                it.isCompleted &&
                    (it.sessionType == SessionType.MAIN_SLEEP || it.sessionType == SessionType.DIARY) &&
                    it.sleepDurationMinutes >= MIN_DURATION_MINUTES
            }
            .sortedBy { it.startTimeMillis }
        if (usable.isEmpty()) return emptyList()

        // X is elapsed 24h days since the first onset, not calendar-date difference:
        // a 24.5h sleeper crosses midnight on night 3, and calendar-day x would
        // call that night "day 3" and shrink the fitted slope.
        val firstStartMillis = usable.first().startTimeMillis
        var previousUnwrapped: Double? = null
        return usable.map { session ->
            val local = Instant.ofEpochMilli(session.startTimeMillis).atZone(zone)
            val minuteOfDay = local.hour * 60 + local.minute
            // Unwrap across midnight: pick the turn count keeping tonight's onset
            // nearest yesterday's, so a 23:50 -> 00:20 drift reads as +30, not -1410.
            val previous = previousUnwrapped
            val unwrapped = if (previous == null) {
                minuteOfDay.toDouble()
            } else {
                val turns = kotlin.math.round((previous - minuteOfDay) / 1440.0).toInt()
                minuteOfDay + turns * 1440.0
            }
            previousUnwrapped = unwrapped
            OnsetPoint(
                dayOffset = kotlin.math.round(
                    (session.startTimeMillis - firstStartMillis) / 86_400_000.0
                ).toDouble(),
                minuteOfDay = minuteOfDay,
                unwrappedMinutes = unwrapped,
                weight = if (session.alarmUsed) ALARM_WEIGHT else 1.0
            )
        }
    }

    companion object {
        const val MIN_NIGHTS = 3
        const val MIN_DURATION_MINUTES = 180

        /** Alarm-pinned onsets still carry signal, at quarter weight. */
        const val ALARM_WEIGHT = 0.25
    }
}
