package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Test

class WearableVitalsFusionUseCaseTest {

    private val baseMs = 1_700_000_000_000L

    private fun epoch(i: Int, stage: SleepStage) = SleepEpoch(
        sessionId = 1L,
        timestampMillis = baseMs + i * EPOCH_DURATION_MS,
        stage = stage,
        movementMagnitude = 0.02f,
        movementVariability = 0.01f
    )

    @Test
    fun `abstains with INSUFFICIENT_DATA below 30 usable epochs`() {
        val epochs = List(40) { epoch(it, SleepStage.DEEP) }
        val samples = List(20) { i ->
            TimestampedVitalSample(epochs[i].timestampMillis, heartRateBpm = 80f)
        }

        val result = WearableVitalsFusionUseCase.assess(epochs, samples, restingHeartRateBpm = 55f)

        assertEquals(WearableFusionStatus.INSUFFICIENT_DATA, result.status)
        // Samples at 0..19 also fall within ±60 s of epochs 20 and 21 (30 s spacing).
        assertEquals(22, result.usableVitalsEpochs)
        assertEquals(WearableVitalsFusionUseCase.MSG_INSUFFICIENT, result.message)
    }

    @Test
    fun `calm HR and steady HRV during DEEP agrees with movement`() {
        val epochs = List(40) { epoch(it, SleepStage.DEEP) }
        val samples = epochs.map {
            TimestampedVitalSample(it.timestampMillis, heartRateBpm = 56f, hrvRmssdMs = 60f)
        }
        val originalStages = epochs.map { it.stage }

        val result = WearableVitalsFusionUseCase.assess(epochs, samples, restingHeartRateBpm = 54f)

        assertEquals(WearableFusionStatus.AGREES, result.status)
        assertEquals(0, result.disagreedDeepEpochs)
        assertEquals(originalStages, epochs.map { it.stage })
    }

    @Test
    fun `elevated HR during DEEP flags LOW_CONFIDENCE_DISAGREEMENT without rewriting stages`() {
        val epochs = List(40) { epoch(it, SleepStage.DEEP) }
        val samples = epochs.mapIndexed { i, e ->
            TimestampedVitalSample(
                timestampMillis = e.timestampMillis,
                heartRateBpm = if (i < 20) 76f else 56f,
                hrvRmssdMs = 60f
            )
        }
        val originalStages = epochs.map { it.stage }

        val result = WearableVitalsFusionUseCase.assess(epochs, samples, restingHeartRateBpm = 56f)

        assertEquals(WearableFusionStatus.LOW_CONFIDENCE_DISAGREEMENT, result.status)
        assertEquals(20, result.disagreedDeepEpochs)
        assertEquals(WearableVitalsFusionUseCase.MSG_DISAGREEMENT, result.message)
        assertEquals(originalStages, epochs.map { it.stage })
    }

    @Test
    fun `suppressed HRV during DEEP flags LOW_CONFIDENCE_DISAGREEMENT`() {
        val epochs = List(40) { epoch(it, SleepStage.DEEP) }
        val samples = epochs.mapIndexed { i, e ->
            TimestampedVitalSample(
                timestampMillis = e.timestampMillis,
                heartRateBpm = 58f,
                hrvRmssdMs = if (i < 16) 25f else 60f
            )
        }

        val result = WearableVitalsFusionUseCase.assess(epochs, samples, restingHeartRateBpm = 56f)

        assertEquals(WearableFusionStatus.LOW_CONFIDENCE_DISAGREEMENT, result.status)
        assertEquals(16, result.disagreedDeepEpochs)
    }
}
