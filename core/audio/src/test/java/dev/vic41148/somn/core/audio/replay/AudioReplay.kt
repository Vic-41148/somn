package dev.vic41148.somn.core.audio.replay

import dev.vic41148.somn.core.audio.AudioCollector
import dev.vic41148.somn.core.audio.AudioEventClassifier
import dev.vic41148.somn.core.audio.BreathingRateEstimator

/** Everything one replay pass observed: classifier events plus the last BRPM. */
data class AudioReplayResult(
    val events: List<DetectedEvent>,
    val lastBrpm: Int?
)

/**
 * Feeds 16 kHz mono samples through the production [AudioEventClassifier] and
 * [BreathingRateEstimator] exactly as SleepTrackingService does: 1-second
 * buffers timestamped from zero, padded to a whole second, followed by four
 * silence buffers so an event still open at the fixture end passes the
 * classifier's quiet hangover and is emitted. Pure JVM - production classes
 * only, no Android types touched. Callers may pass a classifier wired with a
 * mocked YAMNet detailed classifier to exercise the speech-veto path; the
 * default remains the heuristic fallback that golden.json fixtures lock.
 */
object AudioReplay {

    fun replay(
        samples16k: ShortArray,
        classifier: AudioEventClassifier = AudioEventClassifier(),
        breathingRateEstimator: BreathingRateEstimator = BreathingRateEstimator()
    ): AudioReplayResult {
        val events = mutableListOf<DetectedEvent>()
        var lastBrpm: Int? = null
        var bufferIndex = 0

        fun feed(buffer: ShortArray) {
            val timestampMillis = bufferIndex * 1_000L
            classifier.processBuffer(buffer, sessionId = 1L, timestampMillis = timestampMillis)
                ?.let { (event, _) ->
                    events += DetectedEvent(
                        type = event.type.name,
                        startMs = event.timestampMillis,
                        durationSec = event.durationSeconds,
                        intensityDecibels = event.intensityDecibels,
                        hasSpeechVeto = event.hasSpeechVeto,
                        yamnetInferenceFailed = event.yamnetInferenceFailed,
                        maxSpeechFamilyProbability = event.maxSpeechFamilyProbability
                    )
                }
            breathingRateEstimator.estimateBrpm(buffer)?.let { lastBrpm = it }
            bufferIndex++
        }

        var offset = 0
        while (offset < samples16k.size) {
            val end = minOf(offset + AudioCollector.SAMPLE_RATE, samples16k.size)
            val buffer = ShortArray(AudioCollector.SAMPLE_RATE)
            samples16k.copyInto(buffer, destinationOffset = 0, startIndex = offset, endIndex = end)
            feed(buffer)
            offset = end
        }
        repeat(4) { feed(ShortArray(AudioCollector.SAMPLE_RATE)) }

        return AudioReplayResult(events = events, lastBrpm = lastBrpm)
    }
}
