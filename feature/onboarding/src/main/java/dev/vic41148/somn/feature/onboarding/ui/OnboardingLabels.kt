package dev.vic41148.somn.feature.onboarding.ui

import androidx.annotation.StringRes
import dev.vic41148.somn.feature.onboarding.R
import dev.vic41148.somn.core.domain.model.BiologicalSex
import dev.vic41148.somn.core.domain.model.LifeStage
import dev.vic41148.somn.core.domain.model.Chronotype

@get:StringRes
internal val BiologicalSex.labelResource: Int
    get() = when (this) {
        BiologicalSex.MALE -> R.string.onboarding_biologicalsex_male
        BiologicalSex.FEMALE -> R.string.onboarding_biologicalsex_female
        BiologicalSex.NOT_SPECIFIED -> R.string.onboarding_biologicalsex_not_specified
    }

@get:StringRes
internal val LifeStage.labelResource: Int
    get() = when (this) {
        LifeStage.DEFAULT -> R.string.onboarding_lifestage_default
        LifeStage.CYCLING -> R.string.onboarding_lifestage_cycling
        LifeStage.PREGNANT -> R.string.onboarding_lifestage_pregnant
        LifeStage.POSTPARTUM -> R.string.onboarding_lifestage_postpartum
        LifeStage.PERIMENOPAUSE -> R.string.onboarding_lifestage_perimenopause
        LifeStage.MENOPAUSE -> R.string.onboarding_lifestage_menopause
        LifeStage.POST_MENOPAUSE -> R.string.onboarding_lifestage_post_menopause
    }

@get:StringRes
internal val Chronotype.labelResource: Int
    get() = when (this) {
        Chronotype.UNKNOWN -> R.string.onboarding_chronotype_unknown
        Chronotype.DEFINITE_MORNING -> R.string.onboarding_chronotype_definite_morning
        Chronotype.MODERATE_MORNING -> R.string.onboarding_chronotype_moderate_morning
        Chronotype.INTERMEDIATE -> R.string.onboarding_chronotype_intermediate
        Chronotype.MODERATE_EVENING -> R.string.onboarding_chronotype_moderate_evening
        Chronotype.DEFINITE_EVENING -> R.string.onboarding_chronotype_definite_evening
    }

@get:StringRes
internal val LifeStage.descriptionResource: Int
    get() = when (this) {
        LifeStage.DEFAULT -> R.string.onboarding_life_stage_description_default
        LifeStage.CYCLING -> R.string.onboarding_life_stage_description_cycling
        LifeStage.PREGNANT -> R.string.onboarding_life_stage_description_pregnant
        LifeStage.POSTPARTUM -> R.string.onboarding_life_stage_description_postpartum
        LifeStage.PERIMENOPAUSE -> R.string.onboarding_life_stage_description_perimenopause
        LifeStage.MENOPAUSE -> R.string.onboarding_life_stage_description_menopause
        LifeStage.POST_MENOPAUSE -> R.string.onboarding_life_stage_description_post_menopause
    }
