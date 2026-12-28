package dev.vic41148.somn.feature.analytics.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.core.domain.model.AgreementStatus
import dev.vic41148.somn.core.domain.model.AssessmentConfidence
import dev.vic41148.somn.core.domain.model.Chronotype
import dev.vic41148.somn.core.domain.model.MenstrualCyclePhase
import dev.vic41148.somn.core.domain.model.Season
import dev.vic41148.somn.core.domain.model.SeasonalTrendType
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.feature.analytics.R
import dev.vic41148.somn.feature.analytics.TrendMetric

/** Russian labels after a colon start lowercase: "Достоверность: высокая". */
internal fun String.lowercaseFirst(): String =
    replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }

@Composable
internal fun nightsLabel(count: Int): String {
    val isRu = LocalConfiguration.current.locales[0]?.language == "ru"
    val res = if (!isRu) {
        if (count == 1) R.string.analytics_nights_one else R.string.analytics_nights_other
    } else {
        when {
            count % 10 == 1 && count % 100 != 11 -> R.string.analytics_nights_one
            count % 10 in 2..4 && count % 100 !in 12..14 -> R.string.analytics_nights_few
            else -> R.string.analytics_nights_other
        }
    }
    return stringResource(res, count)
}

/** Label-only form ("Night"/"Nights"/"Ночей") for stat readouts that render the count separately. */
@Composable
internal fun nightsWordLabel(count: Int): String {
    val isRu = LocalConfiguration.current.locales[0]?.language == "ru"
    val res = if (!isRu) {
        if (count == 1) R.string.analytics_night_word_one else R.string.analytics_night_word_other
    } else {
        when {
            count % 10 == 1 && count % 100 != 11 -> R.string.analytics_night_word_one
            count % 10 in 2..4 && count % 100 !in 12..14 -> R.string.analytics_night_word_few
            else -> R.string.analytics_night_word_other
        }
    }
    return stringResource(res)
}

@StringRes
internal fun sessionTypeLabelRes(type: SessionType): Int = when (type) {
    SessionType.MAIN_SLEEP -> R.string.session_type_main
    SessionType.NAP -> R.string.session_type_nap
    SessionType.COMMUTE -> R.string.session_type_commute
    SessionType.SHIFT -> R.string.session_type_shift
    SessionType.DIARY -> R.string.session_type_diary
}

@StringRes
internal fun trendMetricLabelRes(metric: TrendMetric): Int = when (metric) {
    TrendMetric.SCORE -> R.string.score
    TrendMetric.DURATION_HOURS -> R.string.duration
    TrendMetric.EFFICIENCY -> R.string.efficiency
    TrendMetric.DEEP_PERCENT -> R.string.trend_metric_deep
    TrendMetric.REM_PERCENT -> R.string.trend_metric_rem
}

@StringRes
internal fun cyclePhaseLabelRes(phase: MenstrualCyclePhase): Int = when (phase) {
    MenstrualCyclePhase.MENSTRUAL -> R.string.cycle_phase_menstrual
    MenstrualCyclePhase.FOLLICULAR -> R.string.cycle_phase_follicular
    MenstrualCyclePhase.OVULATION -> R.string.cycle_phase_ovulation
    MenstrualCyclePhase.LUTEAL -> R.string.cycle_phase_luteal
    MenstrualCyclePhase.PREMENSTRUAL -> R.string.cycle_phase_premenstrual
}

@StringRes
internal fun cyclePhaseImpactRes(phase: MenstrualCyclePhase): Int = when (phase) {
    MenstrualCyclePhase.MENSTRUAL -> R.string.cycle_impact_menstrual
    MenstrualCyclePhase.FOLLICULAR -> R.string.cycle_impact_follicular
    MenstrualCyclePhase.OVULATION -> R.string.cycle_impact_ovulation
    MenstrualCyclePhase.LUTEAL -> R.string.cycle_impact_luteal
    MenstrualCyclePhase.PREMENSTRUAL -> R.string.cycle_impact_premenstrual
}

@StringRes
internal fun chronotypeLabelRes(chronotype: Chronotype): Int = when (chronotype) {
    Chronotype.UNKNOWN -> R.string.chronotype_unknown
    Chronotype.DEFINITE_MORNING -> R.string.chronotype_definite_morning
    Chronotype.MODERATE_MORNING -> R.string.chronotype_moderate_morning
    Chronotype.INTERMEDIATE -> R.string.chronotype_intermediate
    Chronotype.MODERATE_EVENING -> R.string.chronotype_moderate_evening
    Chronotype.DEFINITE_EVENING -> R.string.chronotype_definite_evening
}

@StringRes
internal fun confidenceLabelRes(confidence: AssessmentConfidence): Int = when (confidence) {
    AssessmentConfidence.INSUFFICIENT -> R.string.confidence_insufficient
    AssessmentConfidence.LOW -> R.string.confidence_low
    AssessmentConfidence.MODERATE -> R.string.confidence_moderate
    AssessmentConfidence.HIGH -> R.string.confidence_high
}

@StringRes
internal fun agreementLabelRes(status: AgreementStatus): Int = when (status) {
    AgreementStatus.AGREE -> R.string.agreement_agree
    AgreementStatus.DISAGREE -> R.string.agreement_disagree
    AgreementStatus.INSUFFICIENT_DATA -> R.string.agreement_insufficient
}

@StringRes
internal fun seasonLabelRes(season: Season): Int = when (season) {
    Season.SPRING -> R.string.season_spring
    Season.SUMMER -> R.string.season_summer
    Season.AUTUMN -> R.string.season_autumn
    Season.WINTER -> R.string.season_winter
}

@StringRes
internal fun seasonalTrendLabelRes(type: SeasonalTrendType): Int = when (type) {
    SeasonalTrendType.WINTER_HYPERSOMNIA -> R.string.seasonal_winter_hypersomnia
    SeasonalTrendType.SUMMER_INSOMNIA -> R.string.seasonal_summer_insomnia
    SeasonalTrendType.STABLE -> R.string.seasonal_stable
    SeasonalTrendType.INSUFFICIENT -> R.string.seasonal_insufficient
}
