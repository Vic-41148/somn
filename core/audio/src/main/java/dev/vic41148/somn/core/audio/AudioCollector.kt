package dev.vic41148.somn.core.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** PCM chunk stamped at capture time with overflow-drop count (v0.2.9 Item 1.4). */
data class TimestampedAudioChunk(
    val samples: ShortArray,
    val captureTimestampMillis: Long,
    val droppedBeforeCount: Int = 0
)

/** Diagnostic metadata describing the active [AudioRecord] source and effects. */
data class AudioCaptureMetadata(
    val audioSourceName: String,
    val audioSourceId: Int,
    val usedFallback: Boolean,
    val agcDisabled: Boolean,
    val nsDisabled: Boolean,
    val agcAvailable: Boolean = false,
    val nsAvailable: Boolean = false
)

internal data class EffectDisableOutcome(
    val available: Boolean,
    val disabled: Boolean
)

internal inline fun tryDisableAudioEffect(
    isAvailable: () -> Boolean,
    disable: () -> Boolean
): EffectDisableOutcome = runCatching {
    val available = isAvailable()
    val disabled = if (available) disable() else false
    EffectDisableOutcome(available = available, disabled = disabled)
}.getOrDefault(EffectDisableOutcome(available = false, disabled = false))

internal fun selectAudioSourceCandidates(supportsUnprocessed: Boolean): List<Int> =
    if (supportsUnprocessed) {
        listOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
    } else {
        listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
    }

internal fun audioSourceName(source: Int): String = when (source) {
    MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
    MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
    MediaRecorder.AudioSource.MIC -> "MIC"
    else -> "UNKNOWN_$source"
}

/**
 * Handles recording audio buffers on a dedicated audio-priority thread feeding a
 * bounded drop-oldest queue, decoupled from inference (v0.2.9 Item 1.4).
 * Requires android.permission.RECORD_AUDIO
 */
class AudioCollector(private val context: Context) {

    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var agcEffect: AutomaticGainControl? = null
    @Volatile private var nsEffect: NoiseSuppressor? = null
    @Volatile private var isRecording = false
    @Volatile private var captureThread: Thread? = null
    @Volatile private var inDrainLoop = false
    private val releaseLock = Any()

    private val captureQueue = ArrayBlockingQueue<TimestampedAudioChunk>(CAPTURE_QUEUE_CAPACITY)
    private val pendingDrops = AtomicInteger(0)

    private val _chunkFlow = MutableSharedFlow<TimestampedAudioChunk>(extraBufferCapacity = 10)
    val chunkFlow: Flow<TimestampedAudioChunk> = _chunkFlow.asSharedFlow()

    val audioFlow: Flow<ShortArray> = _chunkFlow.map { it.samples }

    /** Fires if [start] or active capture fails (permission revoked or mic preempted). */
    private val _recordingFailed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val recordingFailed: Flow<Unit> = _recordingFailed.asSharedFlow()

    /** Active capture source/effect metadata populated by [start]. */
    @Volatile var captureMetadata: AudioCaptureMetadata? = null
        private set

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        internal const val CAPTURE_QUEUE_CAPACITY = 8
        internal const val MAX_CONSECUTIVE_READ_ERRORS = 5
        internal const val READ_ERROR_BACKOFF_MS = 50L
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (isRecording) return

        captureQueue.clear()
        pendingDrops.set(0)
        captureMetadata = null

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = maxOf(minBufferSize, SAMPLE_RATE * 2) // 1 second buffer min

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val supportsUnprocessed = runCatching {
            audioManager?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        }.getOrDefault(false)
        val candidates = selectAudioSourceCandidates(supportsUnprocessed)

        var selectedRecorder: AudioRecord? = null
        var selectedSource = MediaRecorder.AudioSource.MIC
        var usedFallback = false
        for ((index, source) in candidates.withIndex()) {
            try {
                val recorder = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    selectedRecorder = recorder
                    selectedSource = source
                    usedFallback = index > 0
                    break
                } else {
                    android.util.Log.w(
                        "AudioCollector",
                        "AudioRecord source=${audioSourceName(source)} failed to initialize (state=${recorder.state})"
                    )
                    runCatching { recorder.release() }
                }
            } catch (e: Exception) {
                android.util.Log.w(
                    "AudioCollector",
                    "AudioRecord source=${audioSourceName(source)} threw ${e.javaClass.simpleName}"
                )
            }
        }

        val recorder = selectedRecorder
        if (recorder == null) {
            android.util.Log.e("AudioCollector", "All AudioRecord source candidates failed to initialize")
            isRecording = false
            releaseRecorderLocked()
            _recordingFailed.tryEmit(Unit)
            return
        }

        val agcOutcome = tryDisableAudioEffect(
            isAvailable = { AutomaticGainControl.isAvailable() },
            disable = {
                AutomaticGainControl.create(recorder.audioSessionId)?.let { agc ->
                    agc.enabled = false
                    agcEffect = agc
                    !agc.enabled
                } ?: false
            }
        )
        val nsOutcome = tryDisableAudioEffect(
            isAvailable = { NoiseSuppressor.isAvailable() },
            disable = {
                NoiseSuppressor.create(recorder.audioSessionId)?.let { ns ->
                    ns.enabled = false
                    nsEffect = ns
                    !ns.enabled
                } ?: false
            }
        )

        audioRecord = recorder
        captureMetadata = AudioCaptureMetadata(
            audioSourceName = audioSourceName(selectedSource),
            audioSourceId = selectedSource,
            usedFallback = usedFallback,
            agcDisabled = agcOutcome.disabled,
            nsDisabled = nsOutcome.disabled,
            agcAvailable = agcOutcome.available,
            nsAvailable = nsOutcome.available
        )

        try {
            recorder.startRecording()
            isRecording = true
            startCaptureThread()
        } catch (e: Exception) {
            android.util.Log.e("AudioCollector", "Failed to start audio recording", e)
            isRecording = false
            releaseRecorderLocked()
            _recordingFailed.tryEmit(Unit)
        }
    }

    private fun startCaptureThread() {
        val thread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val buffer = ShortArray(SAMPLE_RATE)
            var consecutiveErrors = 0
            while (isRecording) {
                val recorder = audioRecord ?: break
                val readResult = try {
                    recorder.read(buffer, 0, buffer.size)
                } catch (e: Exception) {
                    AudioRecord.ERROR_INVALID_OPERATION
                }
                when {
                    readResult > 0 -> {
                        consecutiveErrors = 0
                        val chunkDurationMs = (readResult * 1000L) / SAMPLE_RATE
                        val captureTs = System.currentTimeMillis() - chunkDurationMs
                        enqueueChunk(buffer.copyOf(readResult), captureTs)
                    }
                    readResult == 0 -> {
                        consecutiveErrors = 0
                        runCatching { Thread.sleep(READ_ERROR_BACKOFF_MS) }
                    }
                    else -> {
                        consecutiveErrors++
                        val isFatalImmediate = readResult == AUDIO_ERROR_DEAD_OBJECT ||
                            readResult == AUDIO_ERROR_INVALID_OPERATION ||
                            readResult == AUDIO_ERROR_BAD_VALUE
                        if (isFatalImmediate || consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                            android.util.Log.w(
                                "AudioCollector",
                                "AudioRecord read failed (code=$readResult); stopping mic capture"
                            )
                            isRecording = false
                            _recordingFailed.tryEmit(Unit)
                            break
                        }
                        runCatching { Thread.sleep(READ_ERROR_BACKOFF_MS) }
                    }
                }
            }
            if (!inDrainLoop) {
                releaseRecorderLocked()
            }
        }, "SomnAudioCapture").apply { isDaemon = true }
        captureThread = thread
        thread.start()
    }

    private fun enqueueChunk(samples: ShortArray, captureTimestampMillis: Long) {
        val drops = pendingDrops.getAndSet(0)
        val chunk = TimestampedAudioChunk(
            samples = samples,
            captureTimestampMillis = captureTimestampMillis,
            droppedBeforeCount = drops
        )
        while (!captureQueue.offer(chunk)) {
            captureQueue.poll() ?: break
            pendingDrops.incrementAndGet()
        }
    }

    suspend fun collectLoop() {
        if (!isRecording && captureQueue.isEmpty()) return
        inDrainLoop = true
        try {
            withContext(Dispatchers.IO) {
                while (kotlinx.coroutines.currentCoroutineContext().isActive && (isRecording || captureQueue.isNotEmpty())) {
                    val chunk = captureQueue.poll(100L, TimeUnit.MILLISECONDS) ?: continue
                    _chunkFlow.tryEmit(chunk)
                }
            }
        } finally {
            inDrainLoop = false
            if (!isRecording) {
                releaseRecorderLocked()
            }
        }
    }

    fun stop() {
        if (isRecording || audioRecord != null || captureThread != null) {
            isRecording = false
            try {
                audioRecord?.stop()
            } catch (e: Exception) {
                android.util.Log.w("AudioCollector", "AudioRecord stop failed (${e.javaClass.simpleName})")
            }
            val thread = captureThread
            captureThread = null
            if (thread != null && thread != Thread.currentThread()) {
                thread.interrupt()
                runCatching { thread.join(500L) }
            }
            captureQueue.clear()
            if (!inDrainLoop) {
                releaseRecorderLocked()
            }
        }
    }

    private fun releaseRecorderLocked() {
        synchronized(releaseLock) {
            runCatching { agcEffect?.release() }
            agcEffect = null
            runCatching { nsEffect?.release() }
            nsEffect = null
            try {
                audioRecord?.release()
            } catch (e: Exception) {
                android.util.Log.w("AudioCollector", "AudioRecord release failed (${e.javaClass.simpleName})")
            }
            audioRecord = null
        }
    }
}

internal const val AUDIO_ERROR_DEAD_OBJECT = -6 // AudioRecord.ERROR_DEAD_OBJECT
internal const val AUDIO_ERROR_INVALID_OPERATION = -3 // AudioRecord.ERROR_INVALID_OPERATION
internal const val AUDIO_ERROR_BAD_VALUE = -2 // AudioRecord.ERROR_BAD_VALUE

internal suspend fun runAudioReadLoop(
    bufferSize: Int = AudioCollector.SAMPLE_RATE,
    isStillRecording: suspend () -> Boolean,
    readNext: (ShortArray) -> Int,
    onBuffer: (ShortArray) -> Unit,
    onFailure: (Int) -> Unit,
    backoffMs: Long = AudioCollector.READ_ERROR_BACKOFF_MS,
    maxConsecutiveErrors: Int = AudioCollector.MAX_CONSECUTIVE_READ_ERRORS
) {
    val buffer = ShortArray(bufferSize)
    var consecutiveErrors = 0
    while (isStillRecording()) {
        val readResult = readNext(buffer)
        when {
            readResult > 0 -> {
                consecutiveErrors = 0
                onBuffer(buffer.copyOf(readResult))
            }
            readResult == 0 -> {
                consecutiveErrors = 0
                delay(backoffMs)
            }
            else -> {
                consecutiveErrors++
                val isFatalImmediate = readResult == AUDIO_ERROR_DEAD_OBJECT ||
                    readResult == AUDIO_ERROR_INVALID_OPERATION ||
                    readResult == AUDIO_ERROR_BAD_VALUE
                if (isFatalImmediate || consecutiveErrors >= maxConsecutiveErrors) {
                    onFailure(readResult)
                    return
                }
                delay(backoffMs)
            }
        }
    }
}
