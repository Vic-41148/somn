package dev.vic41148.somn.feature.onboarding.ui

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.Chronotype
import dev.vic41148.somn.feature.onboarding.R

/**
 * Reduced Morningness-Eveningness Questionnaire (rMEQ).
 * 5 questions that produce a score that maps to Chronotype.
 *
 * Research doc §2.11: Chronotype is neurologically determined,
 * encoded in circadian genes (PNAS, WashU, 2025).
 */

data class MeqQuestion(
    val question: String,
    val options: List<MeqOption>
)

data class MeqOption(
    val text: String,
    val score: Int
)

@Composable
private fun localizedMeqQuestions() = listOf(
    MeqQuestion(
        question = stringResource(R.string.meq_q1),
        options = listOf(
            MeqOption(stringResource(R.string.meq_before_630), 5),
            MeqOption(stringResource(R.string.meq_630_745), 4),
            MeqOption(stringResource(R.string.meq_745_945), 3),
            MeqOption(stringResource(R.string.meq_945_1100), 2),
            MeqOption(stringResource(R.string.meq_after_1100), 1)
        )
    ),
    MeqQuestion(
        question = stringResource(R.string.meq_q2),
        options = listOf(
            MeqOption(stringResource(R.string.meq_before_2100), 5),
            MeqOption(stringResource(R.string.meq_2100_2215), 4),
            MeqOption(stringResource(R.string.meq_2215_0030), 3),
            MeqOption(stringResource(R.string.meq_0030_0145), 2),
            MeqOption(stringResource(R.string.meq_after_0145), 1)
        )
    ),
    MeqQuestion(
        question = stringResource(R.string.meq_q3),
        options = listOf(
            MeqOption(stringResource(R.string.meq_very_alert), 4),
            MeqOption(stringResource(R.string.meq_fairly_alert), 3),
            MeqOption(stringResource(R.string.meq_fairly_groggy), 2),
            MeqOption(stringResource(R.string.meq_very_groggy), 1)
        )
    ),
    MeqQuestion(
        question = stringResource(R.string.meq_q4),
        options = listOf(
            MeqOption(stringResource(R.string.meq_morning), 5),
            MeqOption(stringResource(R.string.meq_late_morning), 4),
            MeqOption(stringResource(R.string.meq_afternoon), 3),
            MeqOption(stringResource(R.string.meq_evening), 2),
            MeqOption(stringResource(R.string.meq_night), 1)
        )
    ),
    MeqQuestion(
        question = stringResource(R.string.meq_q5),
        options = listOf(
            MeqOption(stringResource(R.string.meq_definitely_morning), 6),
            MeqOption(stringResource(R.string.meq_more_morning), 4),
            MeqOption(stringResource(R.string.meq_neither), 2),
            MeqOption(stringResource(R.string.meq_more_evening), 1),
            MeqOption(stringResource(R.string.meq_definitely_evening), 0)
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
    val meqQuestions = localizedMeqQuestions()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState())
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back".localized())
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "Your chronotype".localized(),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.chronotype_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(24.dp))

        meqQuestions.forEachIndexed { qIndex, question ->
            Text(
                text = "${qIndex + 1}. ${question.question}",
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
                        text = option.text,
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
                        text = stringResource(
                            R.string.chronotype_result,
                            chronotypeName(chronotype).lowercaseFirst()
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.chronotype_result_description),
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
                Text("Skip".localized())
            }
            Button(
                onClick = onNext,
                enabled = answers.size == meqQuestions.size
            ) {
                Text("Continue".localized())
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
internal fun chronotypeName(chronotype: Chronotype): String = when (chronotype) {
    Chronotype.DEFINITE_MORNING -> stringResource(R.string.chronotype_definite_morning)
    Chronotype.MODERATE_MORNING -> stringResource(R.string.chronotype_moderate_morning)
    Chronotype.INTERMEDIATE -> stringResource(R.string.chronotype_intermediate)
    Chronotype.MODERATE_EVENING -> stringResource(R.string.chronotype_moderate_evening)
    Chronotype.DEFINITE_EVENING -> stringResource(R.string.chronotype_definite_evening)
    Chronotype.UNKNOWN -> chronotype.displayName
}
