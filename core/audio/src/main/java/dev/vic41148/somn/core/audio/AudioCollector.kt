package dev.vic41148.somn.core.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive

/**
 * Handles recording audio buffers.
 * Requires android.permission.RECORD_AUDIO
 */
class AudioCollector(private val context: Context) {

    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var isRecording = false
    @Volatile private var inReadLoop = false
    private val releaseLock = Any()

    private val _audioFlow = MutableSharedFlow<ShortArray>(extraBufferCapacity = 10)
    val audioFlow: Flow<ShortArray> = _audioFlow.asSharedFlow()

    /** Fires if [start] or active capture fails (permission revoked or mic preempted). */
    private val _recordingFailed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val recordingFailed: Flow<Unit> = _recordingFailed.asSharedFlow()

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        internal const val MAX_CONSECUTIVE_READ_ERRORS = 5
        internal const val READ_ERROR_BACKOFF_MS = 50L
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (isRecording) return

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = maxOf(minBufferSize, SAMPLE_RATE * 2) // 1 second buffer min

        try {
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )
            audioRecord = recorder

            if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                recorder.startRecording()
                isRecording = true
            } else {
                android.util.Log.e(
                    "AudioCollector",
                    "AudioRecord failed to initialize (state=${recorder.state})"
                )
                releaseRecorderLocked()
                _recordingFailed.tryEmit(Unit)
            }
        } catch (e: Exception) {
            android.util.Log.e("AudioCollector", "Failed to start audio recording", e)
            isRecording = false
            releaseRecorderLocked()
            _recordingFailed.tryEmit(Unit)
        }
    }

    suspend fun collectLoop() {
        if (!isRecording) return
        inReadLoop = true
        try {
            runAudioReadLoop(
                bufferSize = SAMPLE_RATE,
                isStillRecording = { isRecording && kotlinx.coroutines.currentCoroutineContext().isActive },
                readNext = { buf -> audioRecord?.read(buf, 0, buf.size) ?: AudioRecord.ERROR_INVALID_OPERATION },
                onBuffer = { chunk -> _audioFlow.tryEmit(chunk) },
                onFailure = { code ->
                    android.util.Log.w(
                        "AudioCollector",
                        "AudioRecord read failed (code=$code); stopping mic capture"
                    )
                    isRecording = false
                    _recordingFailed.tryEmit(Unit)
                }
            )
        } finally {
            inReadLoop = false
            if (!isRecording) {
                releaseRecorderLocked()
            }
        }
    }

    fun stop() {
        if (isRecording || audioRecord != null) {
            isRecording = false
            try {
                audioRecord?.stop()
            } catch (e: Exception) {
                android.util.Log.w("AudioCollector", "AudioRecord stop failed (${e.javaClass.simpleName})")
            }
            if (!inReadLoop) {
                releaseRecorderLocked()
            }
        }
    }

    private fun releaseRecorderLocked() {
        synchronized(releaseLock) {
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
