package dev.vic41148.somn.feature.onboarding.ui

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
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back".localized())
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "Neurodivergent sleep".localized(),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = ("ADHD and autism have distinct, measurable effects on sleep. " +
                "Enable these modes to adjust how we score and interpret your data. " +
                "your patterns are valid, not problems to fix.").localized(),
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
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ADHD mode".localized(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = ("Delayed chronotype is neurological, not behavioral. " +
                        "We will not penalize a consistent 1 AM bedtime.").localized(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = adhdEnabled,
                onCheckedChange = onAdhdToggled,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        if (adhdEnabled) {
            Text(
                text = ("- Consistency scored against your pattern, not societal norms\n" +
                    "- Medication timing tracking enabled\n" +
                    "- Wind-down support tailored for ADHD").localized(),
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
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Autism / sensory-sensitive mode".localized(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = ("Sensory differences can affect sleep onset. " +
                        "We provide gentler alarms and scoring that does not penalize you.").localized(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = asdEnabled,
                onCheckedChange = onAsdToggled,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        if (asdEnabled) {
            Text(
                text = ("- Vibration-only alarm option\n" +
                    "- Sleep environment checklist for sensory needs\n" +
                    "- Non-judgmental scoring calibrated to your patterns").localized(),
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
                Text("Continue".localized())
            }
        }
    }
}
