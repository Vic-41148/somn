package dev.vic41148.somn.core.audio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCollectorErrorHandlingTest {

    @Test
    fun `immediate fatal AudioRecord error exits read loop instead of spinning`() = runBlocking {
        var readCalls = 0
        var failureCount = 0
        var emittedChunks = 0

        runAudioReadLoop(
            bufferSize = 256,
            isStillRecording = { readCalls < 100 },
            readNext = {
                readCalls++
                AUDIO_ERROR_DEAD_OBJECT
            },
            onBuffer = { emittedChunks++ },
            onFailure = { failureCount++ },
            backoffMs = 0L
        )

        assertEquals(1, readCalls)
        assertEquals(1, failureCount)
        assertEquals(0, emittedChunks)
    }

    @Test
    fun `repeated generic negative read codes terminate after bounded retries`() = runBlocking {
        var readCalls = 0
        var failureCount = 0

        runAudioReadLoop(
            bufferSize = 256,
            isStillRecording = { readCalls < 100 },
            readNext = {
                readCalls++
                -1
            },
            onBuffer = {},
            onFailure = { failureCount++ },
            backoffMs = 0L
        )

        assertEquals(AudioCollector.MAX_CONSECUTIVE_READ_ERRORS, readCalls)
        assertEquals(1, failureCount)
    }

    @Test
    fun `transient zero-byte read does not trip failure and resets error streak on next data`() = runBlocking {
        val sequence = intArrayOf(-1, 0, 128, -1, 64)
        var idx = 0
        var failureCount = 0
        val chunkSizes = mutableListOf<Int>()

        runAudioReadLoop(
            bufferSize = 256,
            isStillRecording = { idx < sequence.size },
            readNext = { buf ->
                buf[0] = 42
                sequence[idx++]
            },
            onBuffer = { chunkSizes.add(it.size) },
            onFailure = { failureCount++ },
            backoffMs = 0L
        )

        assertEquals(0, failureCount)
        assertEquals(listOf(128, 64), chunkSizes)
        assertTrue(chunkSizes.isNotEmpty())
    }
}
