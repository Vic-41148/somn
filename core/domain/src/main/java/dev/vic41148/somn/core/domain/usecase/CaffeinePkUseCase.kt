package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.exp

/** One logged caffeine intake: milligrams at a point in time. */
data class CaffeineDose(
    val milligrams: Double,
    val takenAtMillis: Long
)

/**
 * 4.12 F15 (D10): the only two profile inputs the caffeine model accepts.
 * No pregnancy multipliers, no invented interactions.
 */
data class CaffeineProfile(
    val smoker: Boolean = false,
    val hormonalContraception: Boolean = false
) {
    /** Elimination half-life in hours: 5.0 default, 3.5 smoker, 7.9 hormonal. */
    val halfLifeHours: Double
        get() = when {
            hormonalContraception -> 7.9
            smoker -> 3.5
            else -> 5.0
        }
}

/** Bedtime snapshot for display: how much of today's peak is left, and when it quarters. */
data class CaffeineOutlook(
    val percentOfPeakAtBedtime: Double,
    val levelAtBedtimeMg: Double,
    val belowQuarterAtMillis: Long?
)

/**
 * One-compartment Bateman caffeine model: first-order absorption (ka) into a
 * single compartment with first-order elimination (ke from the profile
 * half-life). C(t) per dose = mg * ka/(ka-ke) * (e^{-ke t} - e^{-ka t}).
 * An estimate to plan evenings around, labelled as such wherever shown.
 */
class CaffeinePkUseCase(private val profile: CaffeineProfile) {

    val halfLifeHours: Double get() = profile.halfLifeHours

    private val kePerHour: Double get() = LN2 / profile.halfLifeHours
    private val kaPerHour: Double = ABSORPTION_RATE_PER_HOUR

    /** Total milligrams on board at [atMillis] across all doses (future doses ignored). */
    fun levelAt(doses: List<CaffeineDose>, atMillis: Long): Double {
        if (doses.isEmpty()) return 0.0
        val ke = kePerHour
        val ka = kaPerHour
        return doses.sumOf { dose ->
            val elapsedHours = (atMillis - dose.takenAtMillis) / 3_600_000.0
            if (elapsedHours <= 0.0 || dose.milligrams <= 0.0) {
                0.0
            } else {
                dose.milligrams * ka / (ka - ke) *
                    (exp(-ke * elapsedHours) - exp(-ka * elapsedHours))
            }
        }
    }

    /** Highest level reached up to [untilMillis], scanned at minute resolution. */
    fun peakLevel(doses: List<CaffeineDose>, untilMillis: Long): Double {
        val firstDose = doses.minByOrNull { it.takenAtMillis } ?: return 0.0
        var peak = 0.0
        var cursor = firstDose.takenAtMillis
        while (cursor <= untilMillis) {
            peak = maxOf(peak, levelAt(doses, cursor))
            cursor += 60_000L
        }
        return maxOf(peak, levelAt(doses, untilMillis))
    }

    /** Level at [atMillis] as a percentage (0-100) of the peak reached by then. */
    fun percentOfPeakAt(doses: List<CaffeineDose>, atMillis: Long): Double {
        val peak = peakLevel(doses, atMillis)
        if (peak <= 0.0) return 0.0
        return (levelAt(doses, atMillis) / peak * 100.0).coerceIn(0.0, 100.0)
    }

    /**
     * First minute at/after [fromMillis] when the level falls to [percent] of
     * the peak (peak taken over the following week so late doses count).
     * Scanned, not bisected: a second dose can raise the level again, and the
     * honest answer is the first true crossing. Null when it never crosses
     * within a week (or there is nothing to decay).
     */
    fun belowPercentAt(
        doses: List<CaffeineDose>,
        percent: Double,
        fromMillis: Long
    ): Long? {
        if (doses.isEmpty()) return null
        val horizon = fromMillis + WEEK_MILLIS
        val (peak, peakMillis) = peakLevelAndTime(doses, horizon)
        if (peak <= 0.0) return null
        val threshold = peak * percent / 100.0
        // Search only after the peak: before it the level is still rising
        // through every threshold on the way up.
        var cursor = maxOf(fromMillis, peakMillis)
        while (cursor <= horizon) {
            if (levelAt(doses, cursor) <= threshold) return cursor
            cursor += 60_000L
        }
        return null
    }

    private fun peakLevelAndTime(doses: List<CaffeineDose>, untilMillis: Long): Pair<Double, Long> {
        val firstDose = doses.minByOrNull { it.takenAtMillis } ?: return 0.0 to untilMillis
        var peak = 0.0
        var peakMillis = firstDose.takenAtMillis
        var cursor = firstDose.takenAtMillis
        while (cursor <= untilMillis) {
            val level = levelAt(doses, cursor)
            if (level > peak) {
                peak = level
                peakMillis = cursor
            }
            cursor += 60_000L
        }
        return peak to peakMillis
    }

    /** Bedtime snapshot, or null when no dose was logged (nothing to warn about). */
    fun outlook(doses: List<CaffeineDose>, bedtimeMillis: Long): CaffeineOutlook? {
        if (doses.isEmpty()) return null
        return CaffeineOutlook(
            percentOfPeakAtBedtime = percentOfPeakAt(doses, bedtimeMillis),
            levelAtBedtimeMg = levelAt(doses, bedtimeMillis),
            // From the first dose, so an already-cleared morning coffee reports
            // its real crossing time instead of "bedtime".
            belowQuarterAtMillis = belowPercentAt(
                doses, 25.0, doses.minOf { it.takenAtMillis }
            )
        )
    }

    /**
     * Typical bedtime for [date]: median primary-night onset anchored around
     * noon so post-midnight bedtimes (e.g. 00:30) wrap onto [date].plusDays(1)
     * instead of earlier the same morning, and mixed 23:30/00:30 schedules sort
     * continuously across midnight. Defaults to 23:00 on [date] when history is empty.
     */
    fun typicalBedtimeMillis(
        sessions: List<SleepSession>,
        date: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        referenceMillis: Long? = null
    ): Long {
        val offsetsFromNoon = sessions
            .filter { it.isCompleted && it.countsAsPrimaryNight() }
            .sortedByDescending { it.startTimeMillis }
            .take(14)
            .map { session ->
                val local = java.time.Instant.ofEpochMilli(session.startTimeMillis).atZone(zone)
                ((local.hour * 60 + local.minute) - 12 * 60 + 1440) % 1440
            }
            .sorted()
        val medianOffset = if (offsetsFromNoon.isEmpty()) {
            (23 * 60 - 12 * 60) // 23:00 -> 660 minutes past noon
        } else {
            offsetsFromNoon[offsetsFromNoon.size / 2]
        }
        val minuteOfDay = (medianOffset + 12 * 60) % 1440
        if (referenceMillis != null) {
            val onDate = date.atTime(minuteOfDay / 60, minuteOfDay % 60)
                .atZone(zone).toInstant().toEpochMilli()
            return if (onDate > referenceMillis) {
                onDate
            } else {
                date.plusDays(1).atTime(minuteOfDay / 60, minuteOfDay % 60)
                    .atZone(zone).toInstant().toEpochMilli()
            }
        }
        val bedtimeDate = if (minuteOfDay < 12 * 60) date.plusDays(1) else date
        return bedtimeDate.atTime(minuteOfDay / 60, minuteOfDay % 60)
            .atZone(zone).toInstant().toEpochMilli()
    }

    companion object {
        /** Absorption rate constant (per hour); ~30 min to peak for a coffee. */
        const val ABSORPTION_RATE_PER_HOUR = 1.5
        private const val LN2 = 0.6931471805599453
        private const val WEEK_MILLIS = 7L * 24 * 60 * 60 * 1000
    }
}
