package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.RandomAccessFile
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Structured output of a single or multi-window YAMNet inference (4.3 / F02). */
data class YamnetInferenceResult(
    val type: AudioEventType?,
    val confidence: Float,
    val snoreProbability: Float,
    val rawLabel: String?
)

/**
 * Dedicated single-thread actor confining non-thread-safe inference work with a
 * bounded drop-oldest queue and drop counter (4.3 / F02). Pure JVM testable.
 */
class YamnetActor<T>(
    private val capacity: Int = MAX_QUEUE_CAPACITY,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "YamnetActor").apply { isDaemon = true }
    },
    private val work: (FloatArray) -> T,
    private val onClose: () -> Unit = {}
) {
    private data class Request<T>(val window: FloatArray, val future: CompletableFuture<T>)

    private val queue = ArrayBlockingQueue<Request<T>>(capacity)
    private val dropped = AtomicInteger(0)

    val droppedCount: Int get() = dropped.get()

    fun submit(window: FloatArray): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        val req = Request(window, future)
        while (!queue.offer(req)) {
            val oldest = queue.poll() ?: break
            dropped.incrementAndGet()
            oldest.future.cancel(false)
        }
        executor.execute {
            val next = queue.poll() ?: return@execute
            if (next.future.isCancelled) return@execute
            runCatching { work(next.window) }
                .onSuccess { next.future.complete(it) }
                .onFailure { next.future.completeExceptionally(it) }
        }
        return future
    }

    fun close() {
        executor.execute { runCatching { onClose() } }
        executor.shutdown()
    }

    companion object {
        const val MAX_QUEUE_CAPACITY = 8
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

    /** Returns detailed multi-window inference metadata, or null if empty or dropped. */
    override fun classifyDetailed(buffer: ShortArray): YamnetInferenceResult? {
        if (buffer.isEmpty()) return null
        val windows = toYamnetWindows(buffer)
        val futures = windows.map { actor.submit(it) }
        val scores = futures.mapNotNull { future ->
            runCatching { future.get() }.getOrNull()
        }
        val result = YamnetLabels.aggregateWindowScores(scores) ?: return null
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

        /** Slices [buffer] (capped at [MAX_SECONDS]) into non-overlapping 15,600-sample windows. */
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
                offset += WINDOW_SAMPLE_COUNT
            }
            return out
        }
    }
}
