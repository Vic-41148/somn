package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToLong
import kotlin.math.sin

data class AlertnessPoint(
    val hoursSinceWake: Double,
    val timestampMillis: Long,
    val homeostaticH: Float,
    val circadianC: Float,
    val combinedAlertness: Float
)

data class TimeWindow(
    val startMillis: Long,
    val endMillis: Long
)

data class AlertnessCheckIn(
    val timestampMillis: Long,
    val rating: Int
)

data class TwoProcessPrediction(
    val anchorWakeMillis: Long,
    val tauHours: Double,
    val curve: List<AlertnessPoint>,
    val morningPeakWindow: TimeWindow,
    val siestaDipWindow: TimeWindow,
    val eveningPeakWindow: TimeWindow,
    val predictedBedtimeWindow: TimeWindow,
    val isModelEstimate: Boolean = true
)

/**
 * Compact DataStore codec for optional 1–5 alertness check-ins (`ts:rating;...`),
 * keeping the 60 newest entries and clamping ratings to `1..5` (zero DB migration).
 */
object AlertnessCheckInCodec {
    const val MAX_ENTRIES = 60

    fun encode(entries: List<AlertnessCheckIn>): String =
        entries
            .sortedBy { it.timestampMillis }
            .takeLast(MAX_ENTRIES)
            .joinToString(";") { "${it.timestampMillis}:${it.rating.coerceIn(1, 5)}" }

    fun decode(raw: String?): List<AlertnessCheckIn> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(';')
            .mapNotNull { token ->
                val parts = token.split(':')
                if (parts.size != 2) return@mapNotNull null
                val ts = parts[0].toLongOrNull() ?: return@mapNotNull null
                val rating = parts[1].toIntOrNull()?.coerceIn(1, 5) ?: return@mapNotNull null
                AlertnessCheckIn(timestampMillis = ts, rating = rating)
            }
            .sortedBy { it.timestampMillis }
            .takeLast(MAX_ENTRIES)
    }
}

/**
 * Borbely Two-Process alertness model for SuperMemo Sleep Chart Phase 2 (4.14 / #211).
 * Separates homeostatic decay `H(t)` from intrinsic circadian rhythm `C(t)` anchored
 * to natural wake (falling back to latest completed wake when all recent nights used
 * an alarm) and optionally scaled by fitted free-running period `tau`.
 */
class TwoProcessAlertnessUseCase(
    private val driftUseCase: FreeRunningDriftUseCase = FreeRunningDriftUseCase()
) {

    fun homeostaticAlertness(
        hoursSinceWake: Double,
        initialPressureS0: Double = 0.0
    ): Float {
        val base = (1.0 - initialPressureS0.coerceIn(0.0, 0.7))
        return (base * exp(-hoursSinceWake.coerceAtLeast(0.0) / HOMEOSTATIC_DECAY_HOURS))
            .toFloat()
            .coerceIn(0f, 1f)
    }

    fun circadianAlertness(hoursSinceWake: Double, tauHours: Double = 24.0): Float {
        val safeTau = tauHours.coerceIn(MIN_TAU_HOURS, MAX_TAU_HOURS)
        val theta = 2.0 * PI * (hoursSinceWake / safeTau)
        return (0.50 + 0.30 * sin(theta - 0.35 * PI) + 0.20 * cos(2.0 * theta - 0.33 * PI))
            .toFloat()
            .coerceIn(0f, 1f)
    }

    fun predict(
        sessions: List<SleepSession>,
        freeRunning: Boolean = false,
        zone: ZoneId = ZoneId.systemDefault(),
        targetSleepMinutes: Int = 480,
        sleepDebtMinutes: Int = 0,
        nowMillis: Long? = null,
        maxAnchorAgeHours: Int? = null
    ): TwoProcessPrediction? {
        val usable = sessions
            .filter {
                it.isCompleted &&
                    (it.sessionType == SessionType.MAIN_SLEEP ||
                        it.sessionType == SessionType.DIARY ||
                        it.sessionType == SessionType.SHIFT) &&
                    it.sleepDurationMinutes >= MIN_DURATION_MINUTES &&
                    it.endTimeMillis > it.startTimeMillis
            }
            .sortedBy { it.endTimeMillis }
        if (usable.isEmpty()) return null

        // Separate natural wake from alarm-cut wake: prefer the newest natural wake
        // within the last 3 completed nights so an occasional alarm doesn't skew Phase 0.
        val anchorSession = usable.takeLast(3).lastOrNull { !it.alarmUsed } ?: usable.last()
        val anchorWakeMillis = anchorSession.endTimeMillis
        if (nowMillis != null && maxAnchorAgeHours != null &&
            nowMillis - anchorWakeMillis > maxAnchorAgeHours * HOUR_MS
        ) {
            return null
        }

        val tauHours = if (freeRunning) {
            driftUseCase.fit(sessions, zone)?.tauHours?.coerceIn(MIN_TAU_HOURS, MAX_TAU_HOURS) ?: 24.0
        } else {
            24.0
        }
        val scale = tauHours / 24.0

        // Seed initial homeostatic pressure S0 from last night's shortfall and rolling debt.
        // Rested 8h night with 0 debt gives S0 = 0.0 (backward compatible baseline).
        val safeTarget = targetSleepMinutes.coerceAtLeast(1)
        val nightShortfall = ((safeTarget - anchorSession.sleepDurationMinutes).coerceAtLeast(0) / safeTarget.toDouble()) * 0.45
        val debtLoad = (sleepDebtMinutes.coerceAtLeast(0) / 600.0) * 0.25
        val initialPressureS0 = (nightShortfall + debtLoad).coerceIn(0.0, 0.60)

        val anchorLocal = Instant.ofEpochMilli(anchorWakeMillis).atZone(zone).toLocalDateTime()
        fun wallClockMillis(offsetHours: Double): Long =
            anchorLocal.plusMinutes((offsetHours * 60.0).roundToLong())
                .atZone(zone)
                .toInstant()
                .toEpochMilli()

        fun combinedAt(hoursSinceWake: Double): Float {
            val hVal = homeostaticAlertness(hoursSinceWake, initialPressureS0)
            val cVal = circadianAlertness(hoursSinceWake, tauHours)
            return (0.5f * hVal + 0.5f * cVal).coerceIn(0f, 1f)
        }

        val curve = mutableListOf<AlertnessPoint>()
        var h = 0.0
        while (h <= tauHours + 1e-6) {
            val hVal = homeostaticAlertness(h, initialPressureS0)
            val cVal = circadianAlertness(h, tauHours)
            curve.add(
                AlertnessPoint(
                    hoursSinceWake = h,
                    timestampMillis = wallClockMillis(h),
                    homeostaticH = hVal,
                    circadianC = cVal,
                    combinedAlertness = (0.5f * hVal + 0.5f * cVal).coerceIn(0f, 1f)
                )
            )
            h += STEP_HOURS
        }

        val morningPeakHour = bestHourIn(
            start = 1.0 * scale,
            end = 4.5 * scale,
            maximize = true
        ) { combinedAt(it) }
        val siestaDipHour = bestHourIn(
            start = 5.5 * scale,
            end = 9.5 * scale,
            maximize = false
        ) { combinedAt(it) }
        val eveningPeakHour = bestHourIn(
            start = 9.5 * scale,
            end = 14.0 * scale,
            maximize = true
        ) { combinedAt(it) }
        val bedtimeStartHours = (15.5 - initialPressureS0 * 2.5).coerceAtLeast(13.0) * scale
        val bedtimeEndHours = bedtimeStartHours + 1.0 * scale

        return TwoProcessPrediction(
            anchorWakeMillis = anchorWakeMillis,
            tauHours = tauHours,
            curve = curve,
            morningPeakWindow = windowAround(anchorLocal, zone, morningPeakHour, halfWidthHours = 1.0),
            siestaDipWindow = windowAround(anchorLocal, zone, siestaDipHour, halfWidthHours = 0.75),
            eveningPeakWindow = windowAround(anchorLocal, zone, eveningPeakHour, halfWidthHours = 1.0),
            predictedBedtimeWindow = TimeWindow(
                startMillis = wallClockMillis(bedtimeStartHours),
                endMillis = wallClockMillis(bedtimeEndHours)
            ),
            isModelEstimate = true
        )
    }

    private fun bestHourIn(
        start: Double,
        end: Double,
        maximize: Boolean,
        eval: (Double) -> Float
    ): Double {
        var bestH = start
        var bestV = eval(start)
        var t = start
        while (t <= end + 1e-6) {
            val v = eval(t)
            if ((maximize && v > bestV) || (!maximize && v < bestV)) {
                bestV = v
                bestH = t
            }
            t += 0.25
        }
        return bestH
    }

    private fun windowAround(
        anchorLocal: LocalDateTime,
        zone: ZoneId,
        centerHours: Double,
        halfWidthHours: Double
    ): TimeWindow = TimeWindow(
        startMillis = anchorLocal
            .plusMinutes(((centerHours - halfWidthHours).coerceAtLeast(0.0) * 60.0).roundToLong())
            .atZone(zone).toInstant().toEpochMilli(),
        endMillis = anchorLocal
            .plusMinutes(((centerHours + halfWidthHours) * 60.0).roundToLong())
            .atZone(zone).toInstant().toEpochMilli()
    )

    companion object {
        private const val HOMEOSTATIC_DECAY_HOURS = 18.2
        private const val MIN_DURATION_MINUTES = 180
        private const val MIN_TAU_HOURS = 22.0
        private const val MAX_TAU_HOURS = 26.5
        private const val STEP_HOURS = 0.5
        private const val HOUR_MS = 3_600_000L
    }
}
