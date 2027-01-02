package dev.vic41148.somn.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.ui.R
import dev.vic41148.somn.core.ui.theme.ScoreTier

/** Resource for a domain enum, so features can label the same value identically. */
fun SleepStage.labelRes(): Int = when (this) {
    SleepStage.AWAKE -> R.string.stage_awake
    SleepStage.LIGHT -> R.string.stage_light
    SleepStage.DEEP -> R.string.stage_deep
    SleepStage.REM -> R.string.stage_rem
    SleepStage.UNKNOWN -> R.string.stage_unknown
}

/** Compact single-word label for tight chart axes so "Awake" is never clipped. */
fun SleepStage.shortLabelRes(): Int = when (this) {
    SleepStage.AWAKE -> R.string.stage_awake
    SleepStage.REM -> R.string.stage_short_rem
    SleepStage.LIGHT -> R.string.stage_short_light
    SleepStage.DEEP -> R.string.stage_short_deep
    SleepStage.UNKNOWN -> R.string.stage_unknown
}

@Composable
fun SleepStage.localizedDisplayName(): String = stringResource(labelRes())

@Composable
fun ScoreTier.localizedLabel(): String = stringResource(
    when (this) {
        ScoreTier.GREAT -> R.string.score_tier_great
        ScoreTier.GOOD -> R.string.score_tier_good
        ScoreTier.FAIR -> R.string.score_tier_fair
        ScoreTier.POOR -> R.string.score_tier_poor
    }
)
