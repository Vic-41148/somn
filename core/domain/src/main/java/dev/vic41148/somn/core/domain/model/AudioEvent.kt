package dev.vic41148.somn.core.domain.model

enum class AudioEventType {
    SNORE, COUGH, SNEEZE, TALK, BREATHING, MOVEMENT, AMBIENT, DEVICE_NOISE, ANOMALY
}

data class AudioEvent(
    val id: Long = 0,
    val sessionId: Long,
    val timestampMillis: Long,
    val durationSeconds: Int,
    val type: AudioEventType,
    val intensityDecibels: Int,
    val clipPath: String? = null,
    val syncedToNas: Boolean = false,
    /** v16 (4.3): YAMNet top class score in 0..1, null when heuristic fallback ran. */
    val confidence: Float? = null,
    /** v16 (4.3): max probability across snore-family YAMNet classes in 0..1. */
    val snoreProbability: Float? = null,
    /** v16 (4.3): raw AudioSet class label from YAMNet. */
    val rawLabel: String? = null,
    /** v16 (4.3): optional user correction label. */
    val userLabel: String? = null,
    /** v16 (4.4): true when excluded from stats (awake/external audio/device noise); row is retained. */
    val excludedFromStats: Boolean = false,
    /**
     * Transient YAMNet speech-veto telemetry, set by the audio classifier for the
     * tracking service's clip gate. Not persisted: the Room entity/mapper ignore
     * these fields, so the database stays at v16. Null/false when YAMNet did not run.
     */
    val maxSpeechFamilyProbability: Float? = null,
    /** Transient: true when any window's speech-family score hit the veto threshold. */
    val hasSpeechVeto: Boolean = false,
    /** Transient: true when YAMNet was active for this event but inference failed. */
    val yamnetInferenceFailed: Boolean = false
)

/**
 * True when an audio event represents a notable sleep sound worth counting in user-facing
 * summaries ("Sounds heard (N)" / "Sounds" chip): excludes rows marked [AudioEvent.excludedFromStats]
 * as well as background/mechanical types (AMBIENT, DEVICE_NOISE, MOVEMENT).
 */
fun AudioEvent.isNotableSound(): Boolean =
    !excludedFromStats &&
        type != AudioEventType.AMBIENT &&
        type != AudioEventType.DEVICE_NOISE &&
        type != AudioEventType.MOVEMENT

/** Count of notable sleep sounds across this list (excludes ambient, device noise, movement, and excluded rows). */
fun List<AudioEvent>.notableSoundsCount(): Int = count { it.isNotableSound() }
