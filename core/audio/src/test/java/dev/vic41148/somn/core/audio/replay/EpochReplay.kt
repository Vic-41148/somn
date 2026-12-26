package dev.vic41148.somn.core.audio.replay

import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase

/**
 * Feeds recorded epoch rows through the production [ClassifySleepStageUseCase],
 * one classification per row, in file order. Smoothing stays a service-side
 * concern and is deliberately not replayed here - the golden stages lock the
 * raw per-epoch classifier the CSV rows were recorded against.
 */
object EpochReplay {

    fun replay(
        rows: List<EpochRow>,
        classifyStage: ClassifySleepStageUseCase = ClassifySleepStageUseCase()
    ): List<SleepStage> = rows.map { row ->
        classifyStage(row.movementMagnitude, row.movementVariability)
    }
}
