package dev.vic41148.somn.core.audio.replay

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.8 (F13): epoch CSV fixtures replayed through the production stage
 * classifier must reproduce their golden stage sequence exactly.
 */
class EpochReplayHarnessTest {

    @Test
    fun everyEpochFixtureMatchesItsGoldenStages() {
        val goldenText = checkNotNull(javaClass.getResourceAsStream("/replay/golden.json")) {
            "Missing test resource /replay/golden.json"
        }.readBytes().toString(Charsets.UTF_8)
        val golden = GoldenJson.load(goldenText)
        val failures = mutableListOf<String>()

        for (fixture in golden.epochFixtures) {
            val csvText = checkNotNull(
                javaClass.getResourceAsStream("/replay/fixtures/${fixture.name}")
            ) { "Missing test resource /replay/fixtures/${fixture.name}" }
                .readBytes().toString(Charsets.UTF_8)
            val actual = EpochReplay.replay(EpochCsvLoader.parse(csvText)).map { it.name }
            if (actual != fixture.expectedStages) {
                failures += "${fixture.name}: expected ${fixture.expectedStages} but got $actual"
            }
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
