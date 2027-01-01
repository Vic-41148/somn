package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.RandomAccessFile
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Structured output of a single or multi-window YAMNet inference (4.3 / F02). */
data class YamnetInferenceResult(
    val type: AudioEventType?,
    val confidence: Float,
    val snoreProbability: Float,
    val rawLabel: String?,
    /** Max speech-family probability across all scored windows, in 0..1 (direct speech veto input). */
    val maxSpeechFamilyProbability: Float = 0f,
    /**
     * True when YAMNet was asked to score this event but at least one window failed
     * to run. Fail-closed: callers must not save a clip for such an event unless the
     * user explicitly opted in to talk/anomaly clips.
     */
    val inferenceFailed: Boolean = false
) {
    /**
     * Direct speech veto: a single speech-heavy window vetoes the clip, top label
     * aside. Pure threshold comparison on [maxSpeechFamilyProbability]; a failed
     * inference is carried separately by [inferenceFailed] and also fails closed.
     */
    val hasSpeechVeto: Boolean
        get() = maxSpeechFamilyProbability >= YamnetLabels.SPEECH_VETO_THRESHOLD
}

/**
 * Dedicated single-thread actor confining non-thread-safe inference work (4.3 / F02).
 * Pure JVM testable.
 *
 * There is deliberately no bounded drop-oldest queue: a closed event is scored as one
 * batch (see [submitBatch]) and the caller blocks on its result, so at most one batch
 * (max 31 windows for a 30 s event) is ever in flight and no window is silently
 * skipped. The previous 8-slot queue dropped most windows of a long event, which let
 * speech in a dropped window escape the speech veto.
 */
class YamnetActor<T>(
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "YamnetActor").apply { isDaemon = true }
    },
    private val work: (FloatArray) -> T,
    private val onClose: () -> Unit = {}
) {
    // Retained only as legacy telemetry for BedroomAudioClassifier.droppedWindowCount;
    // the actor no longer drops work, so this stays at zero.
    private val dropped = AtomicInteger(0)

    val droppedCount: Int get() = dropped.get()

    fun submit(window: FloatArray): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        try {
            executor.execute {
                runCatching { work(window) }
                    .onSuccess { future.complete(it) }
                    .onFailure { future.completeExceptionally(it) }
            }
        } catch (e: RuntimeException) {
            // Executor already shut down: fail the future instead of throwing past
            // the caller, so callers can treat it as a failed inference (fail-closed).
            future.completeExceptionally(e)
        }
        return future
    }

    /**
     * Scores every window sequentially, in order, as a single actor task. Each window
     * yields its own [Result]: one failing window neither aborts the batch nor drops
     * the remaining windows, so the caller can inspect all of them and fail closed.
     */
    fun submitBatch(windows: List<FloatArray>): CompletableFuture<List<Result<T>>> {
        val future = CompletableFuture<List<Result<T>>>()
        try {
            executor.execute {
                future.complete(windows.map { window -> runCatching { work(window) } })
            }
        } catch (e: RuntimeException) {
            future.completeExceptionally(e)
        }
        return future
    }

    fun close() {
        runCatching { executor.execute { runCatching { onClose() } } }
        executor.shutdown()
    }
}

/**
 * On-device multi-window YAMNet audio classifier confined to a single-thread actor
 * (4.3 / F02). Runs 15,600-sample windows across buffers up to 30 seconds and
 * aggregates per-class scores cleanly.
 */
class YamnetAudioClassifier(modelFile: File) : BedroomAudioClassifier {

    private val interpreter: Interpreter
    private val actor: YamnetActor<FloatArray>

    init {
        val modelBuffer: MappedByteBuffer = RandomAccessFile(modelFile, "r").use { raf ->
            raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
        }
        val options = Interpreter.Options().apply { setNumThreads(INFERENCE_THREADS) }
        interpreter = Interpreter(modelBuffer, options)
        actor = YamnetActor(
            work = { window ->
                val scores = Array(1) { FloatArray(YamnetLabels.CLASS_NAMES.size) }
                interpreter.run(arrayOf(window), scores)
                scores[0]
            },
            onClose = { interpreter.close() }
        )
    }

    override val droppedWindowCount: Int get() = actor.droppedCount

    /**
     * Returns detailed multi-window inference metadata, or null if empty or no window
     * could be scored at all. Every window of the (max 61-window, 50%-overlap) buffer
     * is scored sequentially on the actor - never dropped - so the speech veto inspects
     * the whole event. If any window fails, the aggregated result is returned with
     * [YamnetInferenceResult.inferenceFailed] set (fail-closed for clip saving).
     */
    override fun classifyDetailed(buffer: ShortArray): YamnetInferenceResult? {
        if (buffer.isEmpty()) return null
        val windows = toYamnetWindows(buffer)
        val windowResults = try {
            actor.submitBatch(windows).get()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (e: Exception) {
            return null
        }
        val scores = mutableListOf<FloatArray>()
        var anyWindowFailed = false
        for (windowResult in windowResults) {
            windowResult
                .onSuccess { scores += it }
                .onFailure { anyWindowFailed = true }
        }
        val aggregated = YamnetLabels.aggregateWindowScores(scores) ?: return null
        val result = if (anyWindowFailed) {
            aggregated.copy(inferenceFailed = true)
        } else {
            aggregated
        }
        lastTopClassName = result.rawLabel
        lastTopScore = result.confidence
        return result
    }

    /** Convenience wrapper returning only the mapped [AudioEventType]. */
    override fun classify(buffer: ShortArray): AudioEventType? = classifyDetailed(buffer)?.type

    var lastTopClassName: String? = null
        private set
    var lastTopScore: Float = 0f
        private set

    override fun close() {
        actor.close()
    }

    companion object {
        const val MODEL_FILE_NAME = "yamnet.tflite"
        const val WINDOW_SAMPLE_COUNT = 15_600 // ~0.975s @ 16kHz
        const val WINDOW_HOP_SAMPLES = WINDOW_SAMPLE_COUNT / 2 // 7_800 (~0.4875s, 50% overlap)
        const val MAX_SECONDS = 30
        const val INFERENCE_THREADS = 2
        private const val SHORT_TO_FLOAT_SCALE = 32768f

        /** Single-window helper retained for compatibility with existing callers/tests. */
        fun toYamnetInput(buffer: ShortArray): Array<FloatArray> {
            val window = FloatArray(WINDOW_SAMPLE_COUNT)
            val copyCount = minOf(buffer.size, WINDOW_SAMPLE_COUNT)
            for (i in 0 until copyCount) {
                window[i] = buffer[i] / SHORT_TO_FLOAT_SCALE
            }
            return arrayOf(window)
        }

        /**
         * Slices [buffer] (capped at [MAX_SECONDS]) into 50%-overlapping 15,600-sample
         * windows ([WINDOW_HOP_SAMPLES] = 7,800 hop, matching YAMNet's native framing).
         * A final short buffer is zero-padded to [WINDOW_SAMPLE_COUNT].
         */
        fun toYamnetWindows(buffer: ShortArray): List<FloatArray> {
            if (buffer.isEmpty()) return listOf(FloatArray(WINDOW_SAMPLE_COUNT))
            val cappedLength = minOf(buffer.size, MAX_SECONDS * AudioCollector.SAMPLE_RATE)
            val out = mutableListOf<FloatArray>()
            var offset = 0
            while (offset < cappedLength) {
                val window = FloatArray(WINDOW_SAMPLE_COUNT)
                val copyCount = minOf(WINDOW_SAMPLE_COUNT, cappedLength - offset)
                for (i in 0 until copyCount) {
                    window[i] = buffer[offset + i] / SHORT_TO_FLOAT_SCALE
                }
                out.add(window)
                if (offset + WINDOW_SAMPLE_COUNT >= cappedLength) break
                offset += WINDOW_HOP_SAMPLES
            }
            return out
        }
    }
}
