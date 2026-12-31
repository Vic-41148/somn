package dev.vic41148.somn.core.audio.replay

/** One event the golden file expects a fixture to produce. */
data class ExpectedEvent(
    val type: String,
    val startMs: Long,
    val durationSec: Int
)

/** One event the production classifier actually emitted during replay. */
data class DetectedEvent(
    val type: String,
    val startMs: Long,
    val durationSec: Int,
    val intensityDecibels: Int,
    /** Speech-veto telemetry from the emitted event (not scored against golden.json). */
    val hasSpeechVeto: Boolean = false,
    val yamnetInferenceFailed: Boolean = false,
    val maxSpeechFamilyProbability: Float? = null
)

/** Precision/recall of detected events against golden expectations. */
data class ReplayScore(
    val matched: Int,
    val falsePositives: Int,
    val missed: Int
) {
    val precision: Double
        get() = if (matched + falsePositives == 0) 1.0 else matched.toDouble() / (matched + falsePositives)

    val recall: Double
        get() = if (matched + missed == 0) 1.0 else matched.toDouble() / (matched + missed)
}

/**
 * Greedy one-to-one matching: an expected event matches the first still-unused
 * detected event of the same type starting within [toleranceMs]. Duration is
 * reported in the golden file for readability but deliberately not scored -
 * bout merging makes exact durations an implementation detail, while type
 * and onset are the behaviour regressions must not change silently.
 */
fun scoreEvents(
    expected: List<ExpectedEvent>,
    detected: List<DetectedEvent>,
    toleranceMs: Long = DEFAULT_TOLERANCE_MS
): ReplayScore {
    val used = BooleanArray(detected.size)
    var matched = 0
    for (want in expected) {
        val hit = detected.indices.firstOrNull { index ->
            !used[index] &&
                detected[index].type == want.type &&
                kotlin.math.abs(detected[index].startMs - want.startMs) <= toleranceMs
        }
        if (hit != null) {
            used[hit] = true
            matched++
        }
    }
    return ReplayScore(
        matched = matched,
        falsePositives = detected.size - matched,
        missed = expected.size - matched
    )
}

const val DEFAULT_TOLERANCE_MS = 2_000L
