package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalQualityUseCaseTest {

    private fun epoch(stage: SleepStage, marginDb: Float?, ts: Long = 0L) = SleepEpoch(
        sessionId = 1L,
        timestampMillis = ts,
        stage = stage,
        movementMagnitude = 0.05f,
        movementVariability = 0.01f,
        audioMarginDb = marginDb
    )

    private fun event(
        type: AudioEventType,
        ts: Long = 100_000L,
        durationSec: Int = 2,
        rawLabel: String? = null
    ) = AudioEvent(
        sessionId = 1L,
        timestampMillis = ts,
        durationSeconds = durationSec,
        type = type,
        intensityDecibels = 60,
        rawLabel = rawLabel
    )

    @Test
    fun `mic-off or pre-v16 nights with null margins stay GOOD and baseline eligible`() {
        val assessment = SignalQualityUseCase.assessNightAudioQuality(
            listOf(epoch(SleepStage.LIGHT, null), epoch(SleepStage.DEEP, null))
        )
        assertEquals(NightAudioQuality.GOOD, assessment.quality)
        assertEquals(0, assessment.measuredEpochCount)
        assertFalse(assessment.excludeFromBaselines)
    }

    @Test
    fun `night quality classifies GOOD FAIR and LOW thresholds over sleep epochs`() {
        val good = SignalQualityUseCase.assessNightAudioQuality(
            listOf(
                epoch(SleepStage.LIGHT, 10f),
                epoch(SleepStage.DEEP, 9f),
                epoch(SleepStage.LIGHT, 8f),
                epoch(SleepStage.LIGHT, 12f),
                epoch(SleepStage.AWAKE, 1f) // ignored
            )
        )
        assertEquals(NightAudioQuality.GOOD, good.quality)
        assertFalse(good.excludeFromBaselines)

        val fair = SignalQualityUseCase.assessNightAudioQuality(
            listOf(
                epoch(SleepStage.LIGHT, 4f),
                epoch(SleepStage.LIGHT, 10f),
                epoch(SleepStage.DEEP, 9f),
                epoch(SleepStage.DEEP, 11f)
            )
        )
        assertEquals(NightAudioQuality.FAIR, fair.quality)
        assertEquals(0.25f, fair.lowMarginFraction, 0.0001f)
        assertFalse(fair.excludeFromBaselines)

        val low = SignalQualityUseCase.assessNightAudioQuality(
            listOf(
                epoch(SleepStage.LIGHT, 3f),
                epoch(SleepStage.DEEP, 2f),
                epoch(SleepStage.LIGHT, 8f),
                epoch(SleepStage.DEEP, 9f)
            )
        )
        assertEquals(NightAudioQuality.LOW, low.quality)
        assertEquals(0.50f, low.lowMarginFraction, 0.0001f)
        assertTrue(low.excludeFromBaselines)
    }

    @Test
    fun `filterBaselineEligibleSessions excludes LOW nights without losing others`() {
        val s1 = SleepSession(id = 1L, startTimeMillis = 0L, endTimeMillis = 1000L, isCompleted = true)
        val s2 = SleepSession(id = 2L, startTimeMillis = 2000L, endTimeMillis = 3000L, isCompleted = true)
        val eligible = SignalQualityUseCase.filterBaselineEligibleSessions(
            sessions = listOf(s1, s2),
            epochsBySessionId = mapOf(
                1L to listOf(epoch(SleepStage.LIGHT, 2f), epoch(SleepStage.DEEP, 3f)),
                2L to listOf(epoch(SleepStage.LIGHT, 12f), epoch(SleepStage.DEEP, 14f))
            )
        )
        assertEquals(listOf(s2), eligible)
    }

    @Test
    fun `shouldExcludeAudioEventFromStats gates device noise ambient awake and external audio`() {
        assertTrue(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.DEVICE_NOISE),
                midpointStage = SleepStage.DEEP,
                isExternalMusicActive = false,
                syllabicModulationScore = 0.1f
            )
        )
        assertTrue(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.AMBIENT),
                midpointStage = SleepStage.LIGHT,
                isExternalMusicActive = false,
                syllabicModulationScore = 0.1f
            )
        )
        assertTrue(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.SNORE),
                midpointStage = SleepStage.AWAKE,
                isExternalMusicActive = false,
                syllabicModulationScore = 0.1f
            )
        )
        assertTrue(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.TALK, rawLabel = "Speech"),
                midpointStage = SleepStage.LIGHT,
                isExternalMusicActive = false,
                syllabicModulationScore = 0.60f
            )
        )
        // Lower syllabic threshold applies when Android AudioManager reports music active.
        assertTrue(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.SNORE),
                midpointStage = SleepStage.LIGHT,
                isExternalMusicActive = true,
                syllabicModulationScore = 0.40f
            )
        )
        assertFalse(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.SNORE),
                midpointStage = SleepStage.DEEP,
                isExternalMusicActive = false,
                syllabicModulationScore = 0.40f
            )
        )
        assertFalse(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                event(AudioEventType.COUGH),
                midpointStage = SleepStage.LIGHT,
                isExternalMusicActive = false,
                syllabicModulationScore = 0.20f
            )
        )
    }

    @Test
    fun `shouldExcludeAudioEventFromStats epoch overload matches midpoint epoch within 60s`() {
        val e = event(AudioEventType.SNORE, ts = 100_000L, durationSec = 4) // midpoint = 102_000L
        val epochs = listOf(
            epoch(SleepStage.AWAKE, 10f, ts = 105_000L),
            epoch(SleepStage.DEEP, 10f, ts = 200_000L)
        )
        assertTrue(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                e, epochs, isExternalMusicActive = false, syllabicModulationScore = 0.1f
            )
        )
        val distantOnly = listOf(epoch(SleepStage.AWAKE, 10f, ts = 500_000L))
        assertFalse(
            SignalQualityUseCase.shouldExcludeAudioEventFromStats(
                e, distantOnly, isExternalMusicActive = false, syllabicModulationScore = 0.1f
            )
        )
    }
}
