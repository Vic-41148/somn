package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage

/** Mirrors the ~30s epoch-write cadence in sleep tracking collectors (REL-02 heartbeat). */
const val EPOCH_DURATION_MS = 30_000L

/** Fallback reference variance constant (kept for compatibility; thin histories omit consistency). */
const val DEFAULT_BEDTIME_VARIANCE_MINUTES = 30f

/** Minimum completed primary nights required before scoring bedtime consistency. */
const val MIN_CONSISTENCY_NIGHTS = 3
private const val INITIAL_PLACEMENT_QUIET_MS = 60_000L
private const val TERMINAL_STOP_LIFT_WINDOW_MS = 60_000L
private const val TERMINAL_STOP_PICKUP_WINDOW_MS = 90_000L
private const val LIFT_INSERT_VARIABILITY_SENTINEL = 1.0f

/**
 * Computes circular standard deviation (in minutes) of recent main-sleep/diary
 * bedtimes (up to [maxNights]), including [currentSession] when it is main sleep
 * or diary. Returns `null` when fewer than [minNights] completed primary nights exist
 * so scoring omits and renormalizes consistency instead of fabricating a baseline.
 */
fun bedtimeVarianceMinutes(
    sessions: List<SleepSession>,
    currentSession: SleepSession? = null,
    maxNights: Int = 14,
    minNights: Int = MIN_CONSISTENCY_NIGHTS
): Float? {
    val combined = buildList {
        if (currentSession != null &&
            (currentSession.sessionType == SessionType.MAIN_SLEEP || currentSession.sessionType == SessionType.DIARY)
        ) {
            add(currentSession)
        }
        sessions.filter {
            it.isCompleted &&
                (it.sessionType == SessionType.MAIN_SLEEP || it.sessionType == SessionType.DIARY) &&
                it.sleepDurationMinutes > 0 &&
                it.id != currentSession?.id
        }.sortedByDescending { it.startTimeMillis }
            .forEach { add(it) }
    }.take(maxNights)

    if (combined.size < minNights) return null

    val minutesOfDay = combined.map { s ->
        val zone = runCatching { java.time.ZoneId.of(s.timezoneId) }
            .getOrDefault(java.time.ZoneId.systemDefault())
        val localTime = java.time.Instant.ofEpochMilli(s.startTimeMillis)
            .atZone(zone)
            .toLocalTime()
        localTime.hour * 60 + localTime.minute
    }
    return circularStdevMinutes(minutesOfDay)
}

/**
 * True when [epoch] carries the synthetic physical lift/significant-motion marker
 * emitted by SleepTrackingService (`movementVariability == 1.0f` and no vector
 * features: `featureVersion == null && vecRms == null && deltaThetaMaxDeg == null`).
 * Matches on the marker itself rather than a magnitude threshold so gentler lifts
 * are preserved alongside >= 1.5f lifts.
 */
internal fun isLiftMarkerEpoch(epoch: SleepEpoch): Boolean =
    epoch.featureVersion == null &&
        epoch.vecRms == null &&
        epoch.deltaThetaMaxDeg == null &&
        epoch.movementVariability == LIFT_INSERT_VARIABILITY_SENTINEL

/**
 * True when [sortedEpochs][[index]] is the final epoch and matches the synthetic
 * lift-insert artifact emitted by SleepTrackingService when the user picks up the
 * phone to tap Stop (`AWAKE`, lift marker, within 60 s of [endTimeMillis]).
 */
internal fun isTerminalStopPickupLiftEpoch(
    sortedEpochs: List<SleepEpoch>,
    index: Int,
    endTimeMillis: Long
): Boolean {
    if (index != sortedEpochs.lastIndex || index <= 0) return false
    val epoch = sortedEpochs[index]
    if (epoch.stage != SleepStage.AWAKE) return false
    if (!isLiftMarkerEpoch(epoch)) return false
    val deltaToStop = endTimeMillis - epoch.timestampMillis
    return deltaToStop in -5_000L..TERMINAL_STOP_LIFT_WINDOW_MS
}

/**
 * True when a sleep-to-AWAKE transition at [sortedEpochs][[index]] is an edge placement
 * artifact (inside the first 60 s after tracking start) or a terminal stop pickup wake
 * (either the synthetic lift-insert artifact or any trailing AWAKE run starting within
 * 90 s of [endTimeMillis]).
 */
internal fun isEdgePlacementOrTerminalPickupWake(
    sortedEpochs: List<SleepEpoch>,
    index: Int,
    startTimeMillis: Long,
    endTimeMillis: Long
): Boolean {
    val epoch = sortedEpochs[index]
    if (epoch.timestampMillis - startTimeMillis < INITIAL_PLACEMENT_QUIET_MS) return true
    if (isTerminalStopPickupLiftEpoch(sortedEpochs, index, endTimeMillis)) return true
    val deltaToStop = endTimeMillis - epoch.timestampMillis
    if (deltaToStop !in -5_000L..TERMINAL_STOP_PICKUP_WINDOW_MS) return false
    return (index..sortedEpochs.lastIndex).all { sortedEpochs[it].stage == SleepStage.AWAKE }
}

/**
 * F-2 duration shared by finalization and display: sleep minutes summed from
 * real epoch timestamp spans (each non-awake epoch contributes until the next
 * epoch or session end, capped at one epoch length), capped at the session
 * span rounded up to whole minutes. Burst/duplicate timestamps contribute ~0,
 * so the result can never exceed time in bed. Display callers use this to show
 * honest durations for sessions stored before the fix (e.g. restored backups).
 */
fun timestampDerivedSleepDurationMinutes(
    epochs: List<SleepEpoch>,
    startTimeMillis: Long,
    endTimeMillis: Long
): Int {
    val sortedEpochs = epochs.sortedBy { it.timestampMillis }
    var sleepMillis = 0L
    for (i in sortedEpochs.indices) {
        val epoch = sortedEpochs[i]
        if (epoch.stage == SleepStage.AWAKE) continue
        val epochStart = epoch.timestampMillis
        val nominalEnd = epochStart + EPOCH_DURATION_MS
        val boundary = when {
            i + 1 < sortedEpochs.size -> sortedEpochs[i + 1].timestampMillis
            endTimeMillis > epochStart -> endTimeMillis
            else -> nominalEnd
        }
        val contribution = (minOf(nominalEnd, boundary) - epochStart)
            .coerceIn(0L, EPOCH_DURATION_MS)
        sleepMillis += contribution
    }
    val spanMillis = (endTimeMillis - startTimeMillis).coerceAtLeast(0)
    val durationCapMinutes = ((spanMillis + 59_999L) / 60_000L).toInt()
    return ((sleepMillis / 60_000).toInt()).coerceIn(0, durationCapMinutes)
}

/**
 * Derives completed-session metrics from [epochs] over [[startTimeMillis], [endTimeMillis]).
 * Shared across live tracking completion, incomplete-night recovery, and session time editing (#144)
 * so reported metrics stay identical regardless of which path produced them.
 */
fun summarizeEpochsIntoSession(
    session: SleepSession,
    epochs: List<SleepEpoch>,
    endTimeMillis: Long,
    startTimeMillis: Long = session.startTimeMillis,
    coughCount: Int = session.coughEventCount,
    avgBrpm: Float? = session.avgBreathingRateBrpm,
    isPartial: Boolean = session.isPartial,
    targetSleepMinutes: Int = 480,
    oversleepThresholdMinutes: Int = 120
): SleepSession {
    val sortedEpochs = epochs.sortedBy { it.timestampMillis }
    // UNKNOWN means "asleep, stage not estimable" (F-1): it counts as sleep for
    // duration/debt/readiness, but never enters stage percentages below.
    val sleepEpochs = sortedEpochs.filter { it.stage != SleepStage.AWAKE }
    val deepEpochs = sortedEpochs.filter { it.stage == SleepStage.DEEP }
    val lightEpochs = sortedEpochs.filter { it.stage == SleepStage.LIGHT }
    val remEpochs = sortedEpochs.filter { it.stage == SleepStage.REM }

    val timeInBed = ((endTimeMillis - startTimeMillis) / 60_000).toInt().coerceAtLeast(0)
    val sleepDuration = timestampDerivedSleepDurationMinutes(sortedEpochs, startTimeMillis, endTimeMillis)
    val efficiency = if (timeInBed > 0) {
        (sleepDuration.toFloat() / timeInBed * 100).coerceIn(0f, 100f)
    } else 0f

    // Stage percentages are over epochs with an estimated stage only; an
    // all-UNKNOWN night reports 0/0/0 and is excluded from stage baselines.
    val knownSleepEpochs = deepEpochs.size + lightEpochs.size + remEpochs.size
    val deepPercent = if (knownSleepEpochs > 0) (deepEpochs.size.toFloat() / knownSleepEpochs * 100) else 0f
    val lightPercent = if (knownSleepEpochs > 0) (lightEpochs.size.toFloat() / knownSleepEpochs * 100) else 0f
    val remPercent = if (knownSleepEpochs > 0) (remEpochs.size.toFloat() / knownSleepEpochs * 100) else 0f

    var wakeEvents = 0
    for (i in 1 until sortedEpochs.size) {
        if (sortedEpochs[i].stage == SleepStage.AWAKE &&
            sortedEpochs[i - 1].stage != SleepStage.AWAKE &&
            !isEdgePlacementOrTerminalPickupWake(sortedEpochs, i, startTimeMillis, endTimeMillis)
        ) {
            wakeEvents++
        }
    }

    val firstSleepEpoch = sortedEpochs.firstOrNull { it.stage != SleepStage.AWAKE }
    val onsetMinutes = if (firstSleepEpoch != null) {
        ((firstSleepEpoch.timestampMillis - startTimeMillis) / 60_000).toInt().coerceAtLeast(0)
    } else 0

    return session.copy(
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        sleepDurationMinutes = sleepDuration,
        timeInBedMinutes = timeInBed,
        sleepEfficiency = efficiency,
        sleepOnsetMinutes = onsetMinutes,
        wakeEvents = wakeEvents,
        deepSleepPercent = deepPercent,
        lightSleepPercent = lightPercent,
        remSleepPercent = remPercent,
        avgBreathingRateBrpm = avgBrpm,
        coughEventCount = coughCount,
        isCompleted = true,
        isPartial = isPartial,
        // SESS-03: primary sleep blocks (main sleep and shift work) are compared against the full-night target.
        isOversleep = (session.sessionType == SessionType.MAIN_SLEEP || session.sessionType == SessionType.SHIFT) &&
            sleepDuration > (targetSleepMinutes + oversleepThresholdMinutes)
    )
}
