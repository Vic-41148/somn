package dev.vic41148.somn.feature.analytics.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.usecase.VitalFlag
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.feature.analytics.AnalyticsViewModel
import dev.vic41148.somn.feature.analytics.R

/**
 * R2 vitals dashboard, WHOOP Health Monitor pattern without the hardware: each
 * wearable vital against its own recent range. The screen flags it only on real drift. Ranges
 * are personal (last 14 nights), never population norms. Thin history renders as
 * "needs more nights", never as a false alarm.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VitalsScreen(
    onBack: () -> Unit,
    viewModel: AnalyticsViewModel = hiltViewModel()
) {
    val flags by viewModel.vitalFlags.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.vitals)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when {
                flags == null -> SleepCard(title = stringResource(R.string.vitals_reading)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                    }
                }
                flags!!.isEmpty() -> SleepCard(title = stringResource(R.string.no_wearable_data)) {
                    Text(
                        text = stringResource(R.string.vitals_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                else -> {
                    SleepCard(title = stringResource(R.string.overnight_vitals)) {
                        flags!!.forEach { flag ->
                            VitalRow(flag = flag)
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                    }
                    Text(
                        text = stringResource(R.string.vitals_range_footnote),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun VitalRow(flag: VitalFlag) {
    val (icon, tint) = when {
        !flag.hasData -> Icons.Default.Remove to MaterialTheme.colorScheme.onSurfaceVariant
        flag.inRange -> Icons.Default.Check to MaterialTheme.colorScheme.primary
        else -> Icons.Default.Warning to MaterialTheme.colorScheme.error
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when (flag.label) {
                    "Resting HR" -> stringResource(R.string.resting_hr)
                    "HRV" -> stringResource(R.string.hrv)
                    "SpO2" -> stringResource(R.string.spo2)
                    "Skin temp" -> stringResource(R.string.vitals_skin_temp_short)
                    else -> flag.label
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = when {
                    flag.detail.startsWith("Usual ") -> stringResource(
                        R.string.vitals_usual_range,
                        flag.detail.removePrefix("Usual ")
                    )
                    flag.detail.startsWith("Needs ") -> {
                        val n = Regex("""^Needs (\d+)\+ nights with vitals$""")
                            .find(flag.detail)
                            ?.groupValues
                            ?.get(1)
                            ?.toIntOrNull()
                        if (n != null) stringResource(R.string.vitals_needs_nights, n)
                        else flag.detail
                    }
                    else -> flag.detail
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = flag.value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
