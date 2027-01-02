package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Classifies audio buffers into AudioEvent items using an adaptive 20th-percentile
 * ambient noise floor (3.5 / F01), an unboxed [ShortArray] episode buffer, and
 * YAMNet-first classification with a ZCR heuristic fallback.
 *
 * @param yamnetClassify optional YAMNet-backed classifier (AUDIO-01) - when provided,
 * the finished event's audio is classified by YAMNet first.
 * @param sensitivityOffsetDb user mic sensitivity offset in dB (clamped to -12..+12).
 * Positive values make detection more sensitive (lower trigger threshold).
 * @param noiseFloor rolling ambient noise floor tracker.
 */
class AudioEventClassifier(
    private val yamnetClassify: ((ShortArray) -> AudioEventType?)? = null,
    sensitivityOffsetDb: Float = 0f,
    private val noiseFloor: AdaptiveNoiseFloor = AdaptiveNoiseFloor(),
    private val yamnetClassifyDetailed: ((ShortArray) -> YamnetInferenceResult?)? = null,
    private val onRejectedEvent: ((reason: String, db: Int, dbOverFloor: Double, rawLabel: String?, confidence: Float?) -> Unit)? = null
) {

    companion object {
        private const val MAX_BUFFERED_SECONDS = 30
        private const val QUIET_BUFFERS_TO_CLOSE = 4
        private const val SUB_WINDOW_SAMPLES = 1600 // 100ms at 16kHz for sub-second cough timing
        private const val FLOOR_WINDOW_SAMPLES = 4000 // 250ms at 16kHz (4 Hz floor updates)
        private const val LOUD_THRESHOLD_DB = 45.0
        const val ADAPTIVE_MARGIN_DB = 13.0
        const val MIN_SILENT_ROOM_DB = 36.0
        private const val MAX_ROOM_FLOOR_DB = 70.0
        private const val MIN_FALLBACK_EMIT_DB = 50
        private const val ZCR_COUGH_MIN_ACTIVE_SEC = 0.2
        private const val ZCR_COUGH_MAX_ACTIVE_SEC = 0.8
        private const val ZCR_COUGH_MIN_ZCR = 100
        private const val ZCR_COUGH_MAX_ZCR = 1500
        private const val ZCR_COUGH_MIN_DB = 60.0
        private const val ZCR_COUGH_MIN_MARGIN_DB = 20.0

        /**
         * F-3: below this YAMNet confidence the top class is a guess (the audited
         * night's bogus coughs averaged 0.17), so it must not label the event.
         */
        const val MIN_YAMNET_CONFIDENCE = 0.30f

        /**
         * Direct speech-veto threshold: an event whose max speech-family probability
         * (across every scored window) reaches this value must not save a clip when
         * talk/anomaly clips are not opted in, whatever its top label is. Mirrors
         * [YamnetLabels.SPEECH_VETO_THRESHOLD] (0.70f, chosen in AUDIO_REPORT.md
         * sections 2-3); a test pins the two constants equal.
         */
        const val SPEECH_VETO_THRESHOLD = YamnetLabels.SPEECH_VETO_THRESHOLD
        const val MIN_SENSITIVITY_OFFSET_DB = -12f
        const val MAX_SENSITIVITY_OFFSET_DB = 12f
    }

    private val clampedOffsetDb = sensitivityOffsetDb.coerceIn(
        MIN_SENSITIVITY_OFFSET_DB,
        MAX_SENSITIVITY_OFFSET_DB
    )

    private var loudBufferCount = 0
    private var quietBufferCount = 0
    private var eventStartTime = 0L
    private var maxIntensity = 0
    private var maxDbOverFloor = 0.0

    private var sumZcr = 0L
    private var maxZcr = 0
    private val maxBufferedSamples = MAX_BUFFERED_SECONDS * AudioCollector.SAMPLE_RATE
    private val currentBuffer = ShortArray(maxBufferedSamples)
    private var bufferedSampleCount = 0

    private var epochMarginDbSum = 0.0
    private var epochMarginDbCount = 0

    @Volatile
    var lastBufferWasLoud: Boolean = false
        private set

    val isInOpenEpisode: Boolean
        get() = loudBufferCount > 0

    /**
     * Clears any in-progress open episode buffer and counters after an audio
     * capture buffer drop (v0.2.9 Item 1.4), while keeping the warmed-up
     * ambient [noiseFloor] intact.
     */
    fun resetStreamingState() {
        loudBufferCount = 0
        quietBufferCount = 0
        eventStartTime = 0L
        maxIntensity = 0
        maxDbOverFloor = 0.0
        sumZcr = 0L
        maxZcr = 0
        bufferedSampleCount = 0
        epochMarginDbSum = 0.0
        epochMarginDbCount = 0
        lastBufferWasLoud = false
    }

    /**
     * Returns the mean dB-over-noise-floor observed since the previous call
     * (4.4 / F03), or null if the adaptive floor is not yet warmed up or no
     * buffers arrived. Resets the accumulator on read.
     */
    fun consumeEpochAudioMarginDb(): Float? {
        if (epochMarginDbCount == 0) return null
        val mean = (epochMarginDbSum / epochMarginDbCount).toFloat()
        epochMarginDbSum = 0.0
        epochMarginDbCount = 0
        return mean
    }

    /**
     * Processes an audio buffer and returns an AudioEvent if an event just finished.
     */
    fun processBuffer(buffer: ShortArray, sessionId: Long, timestampMillis: Long): Pair<AudioEvent, ShortArray>? {
        if (buffer.isEmpty()) {
            lastBufferWasLoud = false
            return null
        }
        val rms = calculateRMS(buffer)
        val db = calculateDecibels(rms)
        val zcr = calculateZCR(buffer)
        val dbOverFloor = noiseFloor.dbOverFloor(rms.toFloat())

        val isLoud = if (noiseFloor.isReady) {
            epochMarginDbSum += dbOverFloor
            epochMarginDbCount++
            dbOverFloor >= (ADAPTIVE_MARGIN_DB - clampedOffsetDb) &&
                db > (MIN_SILENT_ROOM_DB - clampedOffsetDb)
        } else {
            db > (LOUD_THRESHOLD_DB - clampedOffsetDb)
        }
        lastBufferWasLoud = isLoud

        // Freeze the ambient floor during open episodes once warm-up has completed,
        // and during warm-up itself if the input is far louder than any plausible
        // ambient room floor (> 70 dB) so sustained loud tones cannot become the baseline.
        val freezeFloor = if (noiseFloor.isReady) {
            isLoud || loudBufferCount > 0
        } else {
            db > MAX_ROOM_FLOOR_DB
        }
        feedNoiseFloor(buffer, freezeFloor)

        if (isLoud) {
            quietBufferCount = 0
            if (loudBufferCount == 0) {
                eventStartTime = timestampMillis
                sumZcr = 0L
                maxZcr = 0
                maxDbOverFloor = 0.0
                bufferedSampleCount = 0
            }
            loudBufferCount++
            if (bufferedSampleCount < maxBufferedSamples) {
                val copyLen = minOf(buffer.size, maxBufferedSamples - bufferedSampleCount)
                buffer.copyInto(currentBuffer, destinationOffset = bufferedSampleCount, startIndex = 0, endIndex = copyLen)
                bufferedSampleCount += copyLen
            }
            if (db > maxIntensity) {
                maxIntensity = db
            }
            if (dbOverFloor > maxDbOverFloor) {
                maxDbOverFloor = dbOverFloor
            }
            sumZcr += zcr
            if (zcr > maxZcr) {
                maxZcr = zcr
            }
            if (bufferedSampleCount >= maxBufferedSamples) {
                return emitCurrentEvent(sessionId, buffer.size)
            }
        } else {
            if (loudBufferCount > 0) {
                quietBufferCount++
                if (quietBufferCount >= QUIET_BUFFERS_TO_CLOSE) {
                    return emitCurrentEvent(sessionId, buffer.size)
                }
            }
        }
        return null
    }

    private fun feedNoiseFloor(buffer: ShortArray, frozen: Boolean) {
        var offset = 0
        while (offset + FLOOR_WINDOW_SAMPLES <= buffer.size) {
            var sumSq = 0.0
            val end = offset + FLOOR_WINDOW_SAMPLES
            for (i in offset until end) {
                val s = buffer[i].toDouble()
                sumSq += s * s
            }
            noiseFloor.push(sqrt(sumSq / FLOOR_WINDOW_SAMPLES).toFloat(), frozen = frozen)
            offset = end
        }
    }

    private fun emitCurrentEvent(sessionId: Long, bufferSize: Int): Pair<AudioEvent, ShortArray>? {
        val durationSec = (loudBufferCount * bufferSize.toDouble()) / AudioCollector.SAMPLE_RATE.toDouble()
        val avgZcr = if (loudBufferCount > 0) (sumZcr / loudBufferCount).toInt() else 0
        val outBuffer = currentBuffer.copyOf(bufferedSampleCount)
        val activeDurationSec = computeActiveDurationSeconds(outBuffer)

        // Fail-closed YAMNet handling: a configured classifier that throws, returns
        // null (no window could be scored), or reports a per-window failure marks
        // this event yamnetInferenceFailed. The heuristic still labels the metadata
        // row below, but the tracking service suppresses the clip for such events
        // when talk/anomaly clips are not opted in. A classifier that was never
        // configured is not a failure - it is the plain heuristic path.
        var yamnetInferenceFailed = false
        val yamnetResult = try {
            yamnetClassifyDetailed?.invoke(outBuffer)
        } catch (e: Exception) {
            yamnetInferenceFailed = true
            null
        }
        if (yamnetClassifyDetailed != null && yamnetResult == null) {
            yamnetInferenceFailed = true
        }
        if (yamnetResult?.inferenceFailed == true) {
            yamnetInferenceFailed = true
        }
        val yamnetType = yamnetResult?.type ?: try {
            yamnetClassify?.invoke(outBuffer)
        } catch (e: Exception) {
            if (yamnetClassify != null) yamnetInferenceFailed = true
            null
        }
        val hasSpeechVeto = yamnetResult?.hasSpeechVeto == true
        // F-3: when YAMNet actually ran, an unmapped top class (e.g. "Silence")
        // or a below-floor confidence is an AMBIENT observation excluded from
        // stats - never a relabeling opportunity for the ZCR heuristic, which
        // turned room tone into hundreds of fake COUGH/SNORE rows. The heuristic
        // still runs untouched when YAMNet is unavailable (no detailed result).
        val yamnetGatedToAmbient = yamnetResult != null &&
            (yamnetResult.type == null || yamnetResult.confidence < MIN_YAMNET_CONFIDENCE)
        if (yamnetResult != null) {
            when {
                yamnetResult.type == null -> onRejectedEvent?.invoke(
                    "yamnet_unmapped",
                    maxIntensity,
                    maxDbOverFloor,
                    yamnetResult.rawLabel,
                    yamnetResult.confidence
                )
                yamnetResult.confidence < MIN_YAMNET_CONFIDENCE -> onRejectedEvent?.invoke(
                    "yamnet_low_conf",
                    maxIntensity,
                    maxDbOverFloor,
                    yamnetResult.rawLabel,
                    yamnetResult.confidence
                )
            }
        }
        val isZcrTransientWindow = activeDurationSec <= ZCR_COUGH_MAX_ACTIVE_SEC && maxZcr < ZCR_COUGH_MAX_ZCR
        val meetsZcrCoughGate = activeDurationSec in ZCR_COUGH_MIN_ACTIVE_SEC..ZCR_COUGH_MAX_ACTIVE_SEC &&
            maxZcr in ZCR_COUGH_MIN_ZCR until ZCR_COUGH_MAX_ZCR &&
            maxIntensity >= (ZCR_COUGH_MIN_DB - clampedOffsetDb) &&
            (!noiseFloor.isReady || maxDbOverFloor >= (ZCR_COUGH_MIN_MARGIN_DB - clampedOffsetDb))
        val zcrAmbiguousTransient = yamnetResult == null && yamnetType == null &&
            isZcrTransientWindow && !meetsZcrCoughGate
        if (zcrAmbiguousTransient) {
            onRejectedEvent?.invoke(
                "zcr_ambiguous_transient",
                maxIntensity,
                maxDbOverFloor,
                null,
                null
            )
        }
        val type = when {
            // F02: DEVICE_NOISE from YAMNet never falls back to ZCR SNORE.
            yamnetType == AudioEventType.DEVICE_NOISE -> AudioEventType.DEVICE_NOISE
            yamnetGatedToAmbient -> AudioEventType.AMBIENT
            yamnetType != null -> yamnetType
            meetsZcrCoughGate -> AudioEventType.COUGH
            zcrAmbiguousTransient -> AudioEventType.AMBIENT
            maxZcr > 2000 || avgZcr > 1000 -> AudioEventType.TALK
            else -> AudioEventType.SNORE
        }

        val event = AudioEvent(
            sessionId = sessionId,
            timestampMillis = eventStartTime,
            durationSeconds = max(1, durationSec.toInt()),
            type = type,
            intensityDecibels = maxIntensity,
            confidence = yamnetResult?.confidence,
            snoreProbability = yamnetResult?.snoreProbability,
            rawLabel = yamnetResult?.rawLabel,
            excludedFromStats = type == AudioEventType.AMBIENT || type == AudioEventType.DEVICE_NOISE,
            maxSpeechFamilyProbability = yamnetResult?.maxSpeechFamilyProbability,
            hasSpeechVeto = hasSpeechVeto,
            yamnetInferenceFailed = yamnetInferenceFailed
        )

        val peakOverFloor = maxDbOverFloor
        val accepted = if (noiseFloor.isReady) {
            val clearsMargin = peakOverFloor >= (ADAPTIVE_MARGIN_DB - clampedOffsetDb)
            val clearsFloor = event.intensityDecibels > (MIN_SILENT_ROOM_DB - clampedOffsetDb)
            if (!clearsMargin) {
                onRejectedEvent?.invoke(
                    "below_margin",
                    event.intensityDecibels,
                    peakOverFloor,
                    yamnetResult?.rawLabel,
                    yamnetResult?.confidence
                )
            } else if (!clearsFloor) {
                onRejectedEvent?.invoke(
                    "below_floor",
                    event.intensityDecibels,
                    peakOverFloor,
                    yamnetResult?.rawLabel,
                    yamnetResult?.confidence
                )
            }
            clearsMargin && clearsFloor
        } else {
            val clearsFallback = event.intensityDecibels > (MIN_FALLBACK_EMIT_DB - clampedOffsetDb)
            if (!clearsFallback) {
                onRejectedEvent?.invoke(
                    "below_floor",
                    event.intensityDecibels,
                    peakOverFloor,
                    yamnetResult?.rawLabel,
                    yamnetResult?.confidence
                )
            }
            clearsFallback
        }

        loudBufferCount = 0
        quietBufferCount = 0
        maxIntensity = 0
        maxDbOverFloor = 0.0
        sumZcr = 0L
        maxZcr = 0
        bufferedSampleCount = 0

        return if (accepted) Pair(event, outBuffer) else null
    }

    private fun computeActiveDurationSeconds(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var activeSubWindows = 0
        val useAdaptive = noiseFloor.isReady
        val subThresholdDb = LOUD_THRESHOLD_DB - clampedOffsetDb
        val adaptiveMarginDb = ADAPTIVE_MARGIN_DB - clampedOffsetDb
        val minSilentRoomDb = MIN_SILENT_ROOM_DB - clampedOffsetDb
        var offset = 0
        while (offset < samples.size) {
            val end = minOf(samples.size, offset + SUB_WINDOW_SAMPLES)
            var sumSq = 0.0
            for (i in offset until end) {
                val s = samples[i].toDouble()
                sumSq += s * s
            }
            val rms = sqrt(sumSq / (end - offset))
            val isSubActive = if (useAdaptive) {
                noiseFloor.dbOverFloor(rms.toFloat()) >= adaptiveMarginDb &&
                    calculateDecibels(rms) > minSilentRoomDb
            } else {
                calculateDecibels(rms) > subThresholdDb
            }
            if (isSubActive) {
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
