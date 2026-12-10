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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.feature.onboarding.R

@Composable
fun SleepGoalScreen(
    targetHours: Float,
    recommendedHours: Float,
    onTargetChanged: (Float) -> Unit,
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
            text = stringResource(R.string.sleep_goal),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.sleep_goal_description, formatSleepDuration(recommendedHours)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(48.dp))

        // Large target display
        val hours = targetHours.toInt()
        val minutes = ((targetHours - hours) * 60).toInt()
        Text(
            text = if (minutes > 0) {
                stringResource(R.string.sleep_duration_hours_minutes, hours, minutes)
            } else {
                stringResource(R.string.sleep_duration_hours, hours)
            },
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = "per night".localized(),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(32.dp))

        // Slider
        Slider(
            value = targetHours,
            onValueChange = { onTargetChanged(roundToHalf(it)) },
            valueRange = 5f..12f,
            steps = 13,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("5h".localized(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("12h".localized(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

@Composable
private fun formatSleepDuration(value: Float): String {
    val hours = value.toInt()
    val minutes = ((value - hours) * 60).toInt()
    return if (minutes > 0) {
        stringResource(R.string.sleep_duration_hours_minutes, hours, minutes)
    } else {
        stringResource(R.string.sleep_duration_hours, hours)
    }
}

private fun roundToHalf(value: Float): Float {
    return (Math.round(value * 2) / 2.0).toFloat()
}
