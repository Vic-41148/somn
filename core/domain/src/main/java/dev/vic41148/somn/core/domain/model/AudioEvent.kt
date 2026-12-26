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
    val excludedFromStats: Boolean = false
)
