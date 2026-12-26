package dev.vic41148.somn.core.audio.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.8: the WAV reader must parse real fixture files and reject garbage loudly. */
class WavTestReaderTest {

    private fun resourceBytes(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing test resource $path" }
            .readBytes()

    @Test
    fun readsCommittedSnoreFixtureAs16Bit16kMono() {
        val wav = WavTestReader.read(resourceBytes("/replay/fixtures/snore.wav"))

        assertEquals(16_000, wav.sampleRate)
        assertEquals(1, wav.channels)
        // 3.2 seconds at 16 kHz.
        assertEquals(51_200, wav.samples.size)
        assertTrue(wav.samples.any { it.toInt() != 0 })
    }

    @Test
    fun rejectsNonWavBytes() {
        assertThrows(IllegalArgumentException::class.java) {
            WavTestReader.read("this is not a wav file at all, not even close".toByteArray())
        }
    }

    @Test
    fun rejectsTruncatedChunk() {
        val bytes = resourceBytes("/replay/fixtures/quiet.wav").copyOf(30)
        assertThrows(IllegalArgumentException::class.java) {
            WavTestReader.read(bytes)
        }
    }

    @Test
    fun downmixesStereoByAveragingChannels() {
        // Hand-built stereo frame stream: L=1000,R=3000 then L=-1000,R=1000.
        val wav = WavData(
            samples = shortArrayOf(1000, 3000, -1000, 1000),
            sampleRate = 16_000,
            channels = 2
        )

        val mono = wav.toMono16k()

        assertEquals(listOf(2000.toShort(), 0.toShort()), mono.toList())
    }

    @Test
    fun resamples8kTo16kDoublingLength() {
        val wav = WavData(samples = ShortArray(800) { 1000 }, sampleRate = 8_000, channels = 1)

        val mono = wav.toMono16k()

        assertEquals(1_600, mono.size)
        assertTrue(mono.all { it == 1000.toShort() })
    }
}
