package dev.vic41148.somn.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.feature.settings.R

/**
 * 3.1: placement preset selector scaling adaptive movement thresholds for
 * damped mattresses and pillow placements. Nightstand steers users toward
 * contactless checking in Sensor Test.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhonePlacementSection(
    placement: PhonePlacement,
    onPlacementChange: (PhonePlacement) -> Unit
) {
    val options = listOf(
        PhonePlacement.MATTRESS to stringResource(R.string.placement_mattress),
        PhonePlacement.ON_PILLOW to stringResource(R.string.placement_on_pillow),
        PhonePlacement.UNDER_PILLOW to stringResource(R.string.placement_under_pillow),
        PhonePlacement.NIGHTSTAND to stringResource(R.string.placement_nightstand)
    )

    SettingSection(title = stringResource(R.string.placement_title)) {
        Text(
            text = stringResource(R.string.placement_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            options.forEach { (option, label) ->
                FilterChip(
                    selected = placement == option,
                    onClick = { onPlacementChange(option) },
                    label = { Text(label) }
                )
            }
        }
        if (placement == PhonePlacement.NIGHTSTAND) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.placement_nightstand_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        }
    }
}
