package dev.vic41148.somn.feature.onboarding.ui

import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.feature.onboarding.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.Chronotype

/**
 * Reduced Morningness-Eveningness Questionnaire (rMEQ).
 * 5 questions that produce a score that maps to Chronotype.
 *
 * Research doc §2.11: Chronotype is neurologically determined,
 * encoded in circadian genes (PNAS, WashU, 2025).
 */

private data class MeqQuestion(
    @StringRes val question: Int,
    val options: List<MeqOption>
)

private data class MeqOption(
    @StringRes val text: Int,
    val score: Int
)

private val meqQuestions = listOf(
    MeqQuestion(
        question = R.string.onboarding_chronotype_question_1,
        options = listOf(
            MeqOption(R.string.onboarding_chronotype_option_1, 5),
            MeqOption(R.string.onboarding_chronotype_option_2, 4),
            MeqOption(R.string.onboarding_chronotype_option_3, 3),
            MeqOption(R.string.onboarding_chronotype_option_4, 2),
            MeqOption(R.string.onboarding_chronotype_option_5, 1)
        )
    ),
    MeqQuestion(
        question = R.string.onboarding_chronotype_question_2,
        options = listOf(
            MeqOption(R.string.onboarding_chronotype_option_6, 5),
            MeqOption(R.string.onboarding_chronotype_option_7, 4),
            MeqOption(R.string.onboarding_chronotype_option_8, 3),
            MeqOption(R.string.onboarding_chronotype_option_9, 2),
            MeqOption(R.string.onboarding_chronotype_option_10, 1)
        )
    ),
    MeqQuestion(
        question = R.string.onboarding_chronotype_question_3,
        options = listOf(
            MeqOption(R.string.onboarding_chronotype_option_11, 4),
            MeqOption(R.string.onboarding_chronotype_option_12, 3),
            MeqOption(R.string.onboarding_chronotype_option_13, 2),
            MeqOption(R.string.onboarding_chronotype_option_14, 1)
        )
    ),
    MeqQuestion(
        question = R.string.onboarding_chronotype_question_4,
        options = listOf(
            MeqOption(R.string.onboarding_chronotype_option_15, 5),
            MeqOption(R.string.onboarding_chronotype_option_16, 4),
            MeqOption(R.string.onboarding_chronotype_option_17, 3),
            MeqOption(R.string.onboarding_chronotype_option_18, 2),
            MeqOption(R.string.onboarding_chronotype_option_19, 1)
        )
    ),
    MeqQuestion(
        question = R.string.onboarding_chronotype_question_5,
        options = listOf(
            MeqOption(R.string.onboarding_chronotype_option_20, 6),
            MeqOption(R.string.onboarding_chronotype_option_21, 4),
            MeqOption(R.string.onboarding_chronotype_option_22, 2),
            MeqOption(R.string.onboarding_chronotype_option_23, 1),
            MeqOption(R.string.onboarding_chronotype_option_24, 0)
        )
    )
)

@Composable
fun ChronotypeQuizScreen(
    answers: Map<Int, Int>,
    chronotype: Chronotype,
    onAnswer: (Int, Int) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState())
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.onboarding_back))
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.onboarding_your_chronotype),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.onboarding_copy_your_circadian_genes_set_your_chronotype_it_is_not_a_lifestyle_choice_we_will_score_your_consistency_against_your_natural_pattern_not_a_universal_ideal),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(24.dp))

        meqQuestions.forEachIndexed { qIndex, question ->
            Text(
                text = "${qIndex + 1}. ${stringResource(question.question)}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            question.options.forEach { option ->
                val isSelected = answers[qIndex] == option.score
                OutlinedCard(
                    onClick = { onAnswer(qIndex, option.score) },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = if (isSelected)
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                        else MaterialTheme.colorScheme.surface
                    )
                ) {
                    Text(
                        text = stringResource(option.text),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // Show the result if all answered.
        if (chronotype != Chronotype.UNKNOWN) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.onboarding_chronotype_result, stringResource(chronotype.labelResource)),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.onboarding_chronotype_target),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onNext) {
                Text(stringResource(R.string.onboarding_skip))
            }
            Button(
                onClick = onNext,
                enabled = answers.size == meqQuestions.size
            ) {
                Text(stringResource(R.string.onboarding_continue))
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
