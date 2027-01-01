package dev.vic41148.somn.core.audio.replay

import dev.vic41148.somn.core.audio.AudioEventClassifier
import dev.vic41148.somn.core.audio.YamnetInferenceResult
import dev.vic41148.somn.core.domain.model.AudioEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.8 (F13): every committed WAV fixture replayed through the production
 * classifier must match its golden expectations exactly (precision and recall
 * both 1.0). The frozen `acceptance` split is asserted separately so a tuning
 * change that breaks it fails by name. Fixtures are synthetic PCM - see
 * FIXTURE_LICENSES.md in the replay resources.
 */
class AudioReplayHarnessTest {

    private fun resourceText(path: String): String =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing test resource $path" }
            .readBytes().toString(Charsets.UTF_8)

    private fun resourceBytes(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing test resource $path" }
            .readBytes()

    private fun replayFixture(name: String): AudioReplayResult {
        val wav = WavTestReader.read(resourceBytes("/replay/fixtures/$name"))
        return AudioReplay.replay(wav.toMono16k())
    }

    private fun replayFixture(
        name: String,
        classifier: AudioEventClassifier
    ): AudioReplayResult {
        val wav = WavTestReader.read(resourceBytes("/replay/fixtures/$name"))
        return AudioReplay.replay(wav.toMono16k(), classifier = classifier)
    }

    private fun mockedYamnetClassifier(
        maxSpeechFamilyProbability: Float
    ): AudioEventClassifier = AudioEventClassifier(
        yamnetClassifyDetailed = {
            YamnetInferenceResult(
                type = AudioEventType.SNORE,
                confidence = 0.9f,
                snoreProbability = 0.9f,
                rawLabel = "Snoring",
                maxSpeechFamilyProbability = maxSpeechFamilyProbability
            )
        }
    )

    @Test
    fun everyAudioFixtureMatchesItsGoldenExpectations() {
        val golden = GoldenJson.load(resourceText("/replay/golden.json"))
        val failures = mutableListOf<String>()

        for (fixture in golden.audioFixtures) {
            // Fresh production instances per fixture, exactly as a session would build.
            val result = replayFixture(fixture.name)
            val score = scoreEvents(fixture.expectedEvents, result.events)
            if (score.precision != 1.0 || score.recall != 1.0) {
                failures += "${fixture.name} (${fixture.split}): expected " +
                    "${fixture.expectedEvents} but detected ${result.events} " +
                    "(matched=${score.matched}, fp=${score.falsePositives}, missed=${score.missed})"
            }
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun acceptanceSplitIsFrozenAndMatches() {
        val golden = GoldenJson.load(resourceText("/replay/golden.json"))
        val acceptance = golden.audioFixtures.filter { it.split == "acceptance" }
        assertTrue("acceptance split must not be empty", acceptance.isNotEmpty())

        for (fixture in acceptance) {
            val result = replayFixture(fixture.name)
            val score = scoreEvents(fixture.expectedEvents, result.events)
            assertEquals(
                "${fixture.name} is in the frozen acceptance split; its golden " +
                    "expectation must never be edited to fit a tuning change",
                1.0, score.precision, 0.0
            )
            assertEquals(1.0, score.recall, 0.0)
        }
    }

    // golden.json stays fallback-only: its loop above replays every fixture with
    // the default heuristic classifier, so a mocked-YAMNet expectation cannot live
    // there without breaking that coverage. The mocked-YAMNet speech-veto replay
    // instead reuses the committed snore.wav fixture through AudioReplay's
    // classifier seam and asserts the veto telemetry on the detected event.
    @Test
    fun mockedYamnetSpeechVetoReplayFlagsSpeechInsideSnoreFixture() {
        val fallback = replayFixture("snore.wav")
        assertEquals(1, fallback.events.size)
        assertFalse(fallback.events.single().hasSpeechVeto)
        assertFalse(fallback.events.single().yamnetInferenceFailed)

        val mocked = replayFixture("snore.wav", mockedYamnetClassifier(0.95f))

        assertEquals(1, mocked.events.size)
        val event = mocked.events.single()
        assertEquals("SNORE", event.type)
        assertEquals(0.95f, event.maxSpeechFamilyProbability!!, 0.0001f)
        assertTrue(event.hasSpeechVeto)
        assertFalse(event.yamnetInferenceFailed)
    }

    @Test
    fun mockedYamnetCleanReplayDoesNotVetoSnoreFixture() {
        val mocked = replayFixture("snore.wav", mockedYamnetClassifier(0.1f))

        val event = mocked.events.single()
        assertEquals("SNORE", event.type)
        assertFalse(event.hasSpeechVeto)
        assertFalse(event.yamnetInferenceFailed)
    }

    @Test
    fun mockedYamnetFailureReplayFailsClosedOnEmittedEvent() {
        val classifier = AudioEventClassifier(
            yamnetClassifyDetailed = { throw IllegalStateException("model died") }
        )

        val mocked = replayFixture("snore.wav", classifier)

        val event = mocked.events.single()
        assertEquals("SNORE", event.type)
        assertFalse(event.hasSpeechVeto)
        assertTrue(event.yamnetInferenceFailed)
    }

    @Test
    fun breathingEstimatorSeesPeriodicSnoreBurstsWhenLoopedToWindowLength() {
        // The estimator needs ~30s of envelope history, far longer than any
        // fixture file; loop the 1s burst pattern in memory (no big fixture)
        // at a 3s period: loud 1s, quiet 2s -> peaks every 3s = 20/min.
        val sampleRate = 16_000
        val oneSecond = ShortArray(sampleRate) { index ->
            (kotlin.math.sin(2 * kotlin.math.PI * 150.0 * index / sampleRate) *
                0.45 * Short.MAX_VALUE).toInt().toShort()
        }
        val threeSeconds = oneSecond + ShortArray(sampleRate * 2)
        val samples = ShortArray(threeSeconds.size * 12)
        repeat(12) { copyIndex ->
            threeSeconds.copyInto(samples, destinationOffset = copyIndex * threeSeconds.size)
        }

        val result = AudioReplay.replay(samples)

        assertNotNull("BRPM estimator never produced a reading", result.lastBrpm)
        assertTrue(
            "BRPM ${result.lastBrpm} outside the estimator's valid 4..40 band",
            result.lastBrpm!! in 4..40
        )
    }
}
