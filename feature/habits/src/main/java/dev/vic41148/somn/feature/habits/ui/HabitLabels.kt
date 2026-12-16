package dev.vic41148.somn.feature.habits.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.core.domain.model.CaffeineSource
import dev.vic41148.somn.core.domain.model.ExerciseIntensity
import dev.vic41148.somn.core.domain.model.ExerciseType
import dev.vic41148.somn.feature.habits.R

@Composable
internal fun CaffeineSource.localizedName(): String = stringResource(when (this) {
    CaffeineSource.COFFEE -> R.string.habit_caffeine_source_coffee
    CaffeineSource.ESPRESSO -> R.string.habit_caffeine_source_espresso
    CaffeineSource.TEA -> R.string.habit_caffeine_source_tea
    CaffeineSource.ENERGY_DRINK -> R.string.habit_caffeine_source_energy_drink
    CaffeineSource.SODA -> R.string.habit_caffeine_source_soda
    CaffeineSource.PRE_WORKOUT -> R.string.habit_caffeine_source_pre_workout
    CaffeineSource.OTHER -> R.string.habit_caffeine_source_other
})

@Composable
internal fun ExerciseType.localizedName(): String = stringResource(when (this) {
    ExerciseType.WALKING -> R.string.habit_exercise_type_walking
    ExerciseType.RUNNING -> R.string.habit_exercise_type_running
    ExerciseType.CYCLING -> R.string.habit_exercise_type_cycling
    ExerciseType.STRENGTH -> R.string.habit_exercise_type_strength
    ExerciseType.YOGA -> R.string.habit_exercise_type_yoga
    ExerciseType.SWIMMING -> R.string.habit_exercise_type_swimming
    ExerciseType.HIIT -> R.string.habit_exercise_type_hiit
    ExerciseType.OTHER -> R.string.habit_exercise_type_other
})

@Composable
internal fun ExerciseIntensity.localizedName(): String = stringResource(when (this) {
    ExerciseIntensity.LIGHT -> R.string.habit_exercise_intensity_light
    ExerciseIntensity.MODERATE -> R.string.habit_exercise_intensity_moderate
    ExerciseIntensity.VIGOROUS -> R.string.habit_exercise_intensity_vigorous
})
