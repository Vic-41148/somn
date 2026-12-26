package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Classifies audio buffers into AudioEvent items.
 * Uses Zero-Crossing Rate (ZCR) alongside duration for classification.
 *
 * @param yamnetClassify optional YAMNet-backed classifier (Task 14, AUDIO-01) - when provided,
 * the finished event's audio is classified by YAMNet first. The ZCR heuristic below only runs
 * as a fallback when YAMNet returns null (silence, or a class this feature does not map - see
 * [YamnetLabels.classNameToAudioEventType]). Kept as a plain lambda rather than a direct
 * [YamnetAudioClassifier] dependency so this class stays Android/TFLite-free and unit-testable.
 */
class AudioEventClassifier(
    private val yamnetClassify: ((ShortArray) -> AudioEventType?)? = null
) {

    companion object {
        // Sustained noise above the "loud" threshold (fan, traffic, a snoring bout that never
        // drops below 45dB) would otherwise keep boxing samples into `currentBuffer` for as long
        // as it lasts, unbounded, for the rest of the night. Cap raw-sample retention once an
        // event has accumulated this much audio. Duration/dB/ZCR stats keep accumulating past
        // this point for classification, only the raw clip itself is capped.
        private const val MAX_BUFFERED_SECONDS = 30

        // Quiet (1s) buffers that must pass before an open event is emitted. Without this
        // hangover every loud burst ends the event: a snoring night (one loud breath every
        // few seconds, all night) produced one event and one saved WAV clip per breath -
        // thousands of rows/clips per night, which then swamped the recordings list and
        // timeline. With it, breaths separated by short quiet gaps merge into one event
        // per bout; a lone cough still emits once its quiet tail has passed.
        private const val QUIET_BUFFERS_TO_CLOSE = 4
        private const val SUB_WINDOW_SAMPLES = 1600 // 100ms at 16kHz for sub-second cough timing
        private const val LOUD_THRESHOLD_DB = 45.0
    }

    private var loudBufferCount = 0
    private var quietBufferCount = 0
    private var eventStartTime = 0L
    private var maxIntensity = 0

    private var sumZcr = 0L
    private var maxZcr = 0
    private val currentBuffer = mutableListOf<Short>()
    private val maxBufferedSamples = MAX_BUFFERED_SECONDS * AudioCollector.SAMPLE_RATE

    /**
     * Processes an audio buffer and returns an AudioEvent if an event just finished.
     */
    fun processBuffer(buffer: ShortArray, sessionId: Long, timestampMillis: Long): Pair<AudioEvent, ShortArray>? {
        val rms = calculateRMS(buffer)
        val db = calculateDecibels(rms)
        val zcr = calculateZCR(buffer)

        // Simple thresholding: e.g. > 45dB is considered "loud"
        val isLoud = db > 45

        if (isLoud) {
            quietBufferCount = 0
            if (loudBufferCount == 0) {
                eventStartTime = timestampMillis
                sumZcr = 0L
                maxZcr = 0
                currentBuffer.clear()
            }
            loudBufferCount++
            if (currentBuffer.size < maxBufferedSamples) {
                currentBuffer.addAll(buffer.toList())
            }
            if (db > maxIntensity) {
                maxIntensity = db
            }
            sumZcr += zcr
            if (zcr > maxZcr) {
                maxZcr = zcr
            }
            // Sustained loud audio (e.g. music, TV) never drops below the loud threshold, so the
            // event would otherwise stay open forever and never be emitted -- a whole loud night
            // yields zero events. Once the raw clip buffer is full, flush the accumulated run as a
            // bounded event and restart, so continuous noise still produces periodic visible events.
            if (currentBuffer.size >= maxBufferedSamples) {
                return emitCurrentEvent(sessionId, buffer.size)
            }
        } else {
            if (loudBufferCount > 0) {
                quietBufferCount++
                if (quietBufferCount >= QUIET_BUFFERS_TO_CLOSE) {
                    // Event finished: sustained quiet, not just one quiet breath gap.
                    return emitCurrentEvent(sessionId, buffer.size)
                }
            }
        }
        return null
    }

    private fun emitCurrentEvent(sessionId: Long, bufferSize: Int): Pair<AudioEvent, ShortArray>? {
        val durationSec = (loudBufferCount * bufferSize.toDouble()) / AudioCollector.SAMPLE_RATE.toDouble()
        val avgZcr = if (loudBufferCount > 0) (sumZcr / loudBufferCount).toInt() else 0
        val outBuffer = currentBuffer.toShortArray()
        val activeDurationSec = computeActiveDurationSeconds(outBuffer)

        val type = yamnetClassify?.invoke(outBuffer) ?: when {
            // Duration & ZCR heuristic classification (fallback when YAMNet is
            // disabled, or returned null for this buffer). Measure active 100ms sub-windows
            // so short coughs (<0.8s) inside 1-second production buffers stay detectable (F-33).
            activeDurationSec in 0.05..0.8 && maxZcr < 1500 -> AudioEventType.COUGH
            maxZcr > 2000 || avgZcr > 1000 -> AudioEventType.TALK
            else -> AudioEventType.SNORE
        }

        val event = AudioEvent(
            sessionId = sessionId,
            timestampMillis = eventStartTime,
            durationSeconds = max(1, durationSec.toInt()),
            type = type,
            intensityDecibels = maxIntensity
        )

        loudBufferCount = 0
        quietBufferCount = 0
        maxIntensity = 0
        sumZcr = 0L
        maxZcr = 0
        currentBuffer.clear()

        // Only return events > some min threshold to avoid noise
        return if (event.intensityDecibels > 50) Pair(event, outBuffer) else null
    }

    private fun computeActiveDurationSeconds(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var activeSubWindows = 0
        var offset = 0
        while (offset < samples.size) {
            val end = minOf(samples.size, offset + SUB_WINDOW_SAMPLES)
            var sumSq = 0.0
            for (i in offset until end) {
                val s = samples[i].toDouble()
                sumSq += s * s
            }
            val rms = sqrt(sumSq / (end - offset))
            if (calculateDecibels(rms) > LOUD_THRESHOLD_DB) {
                activeSubWindows++
            }
            offset = end
        }
        return (activeSubWindows * SUB_WINDOW_SAMPLES) / AudioCollector.SAMPLE_RATE.toDouble()
    }

    private fun calculateRMS(buffer: ShortArray): Double {
        var sum = 0.0
        for (sample in buffer) {
            sum += sample * sample
        }
        return sqrt(sum / buffer.size)
    }

    private fun calculateDecibels(rms: Double): Int {
        if (rms <= 0) return 0
        // Reference value based on 16-bit PCM max (32768)
        return (20 * log10(rms)).toInt()
    }
    
    private fun calculateZCR(buffer: ShortArray): Int {
        var zeroCrossings = 0
        for (i in 1 until buffer.size) {
            if ((buffer[i - 1] > 0 && buffer[i] <= 0) || (buffer[i - 1] < 0 && buffer[i] >= 0)) {
                zeroCrossings++
            }
        }
        return zeroCrossings
    }
}
