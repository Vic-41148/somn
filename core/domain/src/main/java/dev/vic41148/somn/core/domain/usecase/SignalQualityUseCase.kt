package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import kotlin.math.abs

enum class NightAudioQuality {
    GOOD,
    FAIR,
    LOW
}

data class NightAudioQualityAssessment(
    val quality: NightAudioQuality,
    val lowMarginFraction: Float,
    val measuredEpochCount: Int,
    val excludeFromBaselines: Boolean
)

/**
 * Pure domain quality assessment and external-audio event gating (4.4 / F03).
 * Nights and events are flagged rather than deleted so raw history stays intact.
 */
object SignalQualityUseCase {

    const val LOW_MARGIN_THRESHOLD_DB = 6.0f
    const val FAIR_LOW_FRACTION_THRESHOLD = 0.25f
    const val LOW_QUALITY_FRACTION_THRESHOLD = 0.50f
    const val SYLLABIC_THRESHOLD_DEFAULT = 0.55f
    const val SYLLABIC_THRESHOLD_MUSIC_ACTIVE = 0.35f
    private const val MIDPOINT_EPOCH_MAX_DELTA_MS = 60_000L

    val EXTERNAL_AUDIO_LABELS: Set<String> = setOf(
        "Music",
        "Television",
        "Radio",
        "Speech",
        "Conversation",
        "Narration, monologue",
        "Hubbub, speech noise, speech babble"
    )

    /**
     * Classifies a night's audio quality from the fraction of sleep epochs whose
     * [SleepEpoch.audioMarginDb] fell below [LOW_MARGIN_THRESHOLD_DB].
     * Mic-off or pre-v16 nights (zero measured sleep epochs) return [NightAudioQuality.GOOD]
     * and remain eligible for baselines.
     */
    fun assessNightAudioQuality(epochs: List<SleepEpoch>): NightAudioQualityAssessment {
        val measured = epochs.filter { it.stage != SleepStage.AWAKE && it.audioMarginDb != null }
        if (measured.isEmpty()) {
            return NightAudioQualityAssessment(
                quality = NightAudioQuality.GOOD,
                lowMarginFraction = 0f,
                measuredEpochCount = 0,
                excludeFromBaselines = false
            )
        }
        val lowCount = measured.count { it.audioMarginDb!! < LOW_MARGIN_THRESHOLD_DB }
        val lowFraction = lowCount.toFloat() / measured.size.toFloat()
        val quality = when {
            lowFraction >= LOW_QUALITY_FRACTION_THRESHOLD -> NightAudioQuality.LOW
            lowFraction >= FAIR_LOW_FRACTION_THRESHOLD -> NightAudioQuality.FAIR
            else -> NightAudioQuality.GOOD
        }
        return NightAudioQualityAssessment(
            quality = quality,
            lowMarginFraction = lowFraction,
            measuredEpochCount = measured.size,
            excludeFromBaselines = quality == NightAudioQuality.LOW
        )
    }

    /**
     * Excludes sessions assessed as [NightAudioQuality.LOW] from baseline calculations
     * without deleting any session rows.
     */
    fun filterBaselineEligibleSessions(
        sessions: List<SleepSession>,
        epochsBySessionId: Map<Long, List<SleepEpoch>>
    ): List<SleepSession> = sessions.filter { session ->
        !assessNightAudioQuality(epochsBySessionId[session.id].orEmpty()).excludeFromBaselines
    }

    /**
     * Returns true when [event] should be retained in storage but excluded from
     * sleep-audio statistics and anti-snore nudges.
     */
    fun shouldExcludeAudioEventFromStats(
        event: AudioEvent,
        midpointStage: SleepStage?,
        isExternalMusicActive: Boolean,
        syllabicModulationScore: Float
    ): Boolean {
        if (event.type == AudioEventType.DEVICE_NOISE || event.type == AudioEventType.AMBIENT) {
            return true
        }
        if (midpointStage == SleepStage.AWAKE) {
            return true
        }
        val syllabicThreshold = if (isExternalMusicActive) {
            SYLLABIC_THRESHOLD_MUSIC_ACTIVE
        } else {
            SYLLABIC_THRESHOLD_DEFAULT
        }
        val isExternalDominant = syllabicModulationScore >= syllabicThreshold && (
            isExternalMusicActive ||
                event.type == AudioEventType.TALK ||
                event.rawLabel in EXTERNAL_AUDIO_LABELS
            )
        return isExternalDominant
    }

    /**
     * Convenience overload locating the epoch closest to [event]'s midpoint within
     * 60 seconds.
     */
    fun shouldExcludeAudioEventFromStats(
        event: AudioEvent,
        epochs: List<SleepEpoch>,
        isExternalMusicActive: Boolean,
        syllabicModulationScore: Float
    ): Boolean {
        val midpointMs = event.timestampMillis + event.durationSeconds * 500L
        val nearestEpoch = epochs.minByOrNull { abs(it.timestampMillis - midpointMs) }
            ?.takeIf { abs(it.timestampMillis - midpointMs) <= MIDPOINT_EPOCH_MAX_DELTA_MS }
        return shouldExcludeAudioEventFromStats(
            event = event,
            midpointStage = nearestEpoch?.stage,
            isExternalMusicActive = isExternalMusicActive,
            syllabicModulationScore = syllabicModulationScore
        )
    }
}
