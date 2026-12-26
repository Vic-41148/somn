package dev.vic41148.somn.core.audio.replay

import java.io.InputStream

/**
 * 3.8 (F13): tiny pure-Kotlin 16-bit PCM WAV reader for host-JVM replay tests.
 * Zero Android imports by design - the harness must run wherever the
 * production classifiers run on the JVM, with no emulator audio involved.
 *
 * Supports PCM16 WAV (mono or interleaved multi-channel); [toMono16k]
 * downmixes and linearly resamples to the 16 kHz mono stream production
 * audio processing expects.
 */
data class WavData(
    val samples: ShortArray,
    val sampleRate: Int,
    val channels: Int
) {
    fun toMono16k(): ShortArray {
        val mono = if (channels == 1) {
            samples
        } else {
            ShortArray(samples.size / channels) { frame ->
                var sum = 0
                for (channel in 0 until channels) {
                    sum += samples[frame * channels + channel]
                }
                (sum / channels).toShort()
            }
        }
        if (sampleRate == TARGET_SAMPLE_RATE) return mono
        require(sampleRate > 0) { "Invalid WAV sample rate: $sampleRate" }
        val outLength = (mono.size.toLong() * TARGET_SAMPLE_RATE / sampleRate).toInt()
        return ShortArray(outLength) { index ->
            val position = index.toDouble() * sampleRate / TARGET_SAMPLE_RATE
            val base = position.toInt()
            val next = minOf(base + 1, mono.lastIndex)
            val fraction = (position - base).toFloat()
            (mono[base] * (1f - fraction) + mono[next] * fraction).toInt().toShort()
        }
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000
    }
}

object WavTestReader {

    fun read(bytes: ByteArray): WavData {
        require(bytes.size >= 44) { "WAV too small to contain a header: ${bytes.size} bytes" }
        require(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "Missing RIFF header" }
        require(String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "Missing WAVE header" }

        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var audioFormat = -1
        var dataOffset = -1
        var dataLength = 0

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = readIntLe(bytes, offset + 4)
            val chunkStart = offset + 8
            require(chunkStart + chunkSize <= bytes.size) {
                "WAV chunk $chunkId at $offset declares $chunkSize bytes past end of file"
            }
            when (chunkId) {
                "fmt " -> {
                    require(chunkSize >= 16) { "fmt chunk too small: $chunkSize" }
                    audioFormat = readShortLe(bytes, chunkStart).toInt()
                    channels = readShortLe(bytes, chunkStart + 2).toInt()
                    sampleRate = readIntLe(bytes, chunkStart + 4)
                    bitsPerSample = readShortLe(bytes, chunkStart + 14).toInt()
                }
                "data" -> {
                    dataOffset = chunkStart
                    dataLength = chunkSize
                }
            }
            // RIFF chunks are word-aligned: odd sizes carry one pad byte.
            offset = chunkStart + chunkSize + (chunkSize % 2)
        }

        require(audioFormat == 1) { "Unsupported WAV audio format $audioFormat (need PCM=1)" }
        require(bitsPerSample == 16) { "Unsupported WAV bits per sample $bitsPerSample (need 16)" }
        require(channels >= 1) { "WAV declares $channels channels" }
        require(dataOffset >= 0) { "WAV has no data chunk" }
        require(dataLength % (2 * channels) == 0) {
            "WAV data length $dataLength is not a whole number of 16-bit frames"
        }

        val samples = ShortArray(dataLength / 2) { index ->
            val at = dataOffset + index * 2
            ((bytes[at].toInt() and 0xFF) or (bytes[at + 1].toInt() shl 8)).toShort()
        }
        return WavData(samples = samples, sampleRate = sampleRate, channels = channels)
    }

    fun read(input: InputStream): WavData = read(input.readBytes())

    private fun readShortLe(bytes: ByteArray, offset: Int): Short =
        ((bytes[offset].toInt() and 0xFF) or (bytes[offset + 1].toInt() shl 8)).toShort()

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            (bytes[offset + 3].toInt() shl 24)
}
