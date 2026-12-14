package dev.vic41148.somn.feature.onboarding.ui

import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.feature.onboarding.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun NeurodivergentScreen(
    adhdEnabled: Boolean,
    onAdhdToggled: (Boolean) -> Unit,
    asdEnabled: Boolean,
    onAsdToggled: (Boolean) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit
) {
    // Body scrolls, footer stays pinned. This was one unscrollable Column. A weight(1f) Spacer
    // held the footer down. This worked until the content above outgrew the viewport (a large
    // system font scale, or the optional sections below expanding). Then the spacer
    // collapsed to zero and pushed the buttons off the bottom with no way to scroll to them.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .padding(top = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.onboarding_back))
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.onboarding_neurodivergent_sleep),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.onboarding_copy_adhd_and_autism_have_distinct_measurable_effects_on_sleep_enable_these_modes_to_adjust_how_we_score_and_interpret_your_data_your_patterns_are_valid_not_problems_to_fix),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(32.dp))

        // ADHD toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.onboarding_adhd_mode),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.onboarding_copy_delayed_chronotype_is_neurological_not_behavioral_we_will_not_penalize_a_consistent_1_am_bedtime),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = adhdEnabled,
                onCheckedChange = onAdhdToggled
            )
        }

        if (adhdEnabled) {
            Text(
                text = "- Consistency scored against your pattern, not societal norms\n" +
                    "- Medication timing tracking enabled\n" +
                    "- Wind-down support tailored for ADHD",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ASD toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.onboarding_autism_sensory_sensitive_mode),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.onboarding_copy_sensory_differences_can_affect_sleep_onset_we_provide_gentler_alarms_and_scoring_that_does_not_penalize_you),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = asdEnabled,
                onCheckedChange = onAsdToggled
            )
        }

        if (asdEnabled) {
            Text(
                text = "- Vibration-only alarm option\n" +
                    "- Sleep environment checklist for sensory needs\n" +
                    "- Non-judgmental scoring calibrated to your patterns",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
            )
        }

            Spacer(modifier = Modifier.height(24.dp))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            horizontalArrangement = Arrangement.End
        ) {
            Button(onClick = onNext) {
                Text(stringResource(R.string.onboarding_continue))
            }
        }
    }
}
