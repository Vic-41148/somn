package dev.vic41148.somn.feature.winddown.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.feature.winddown.R

internal const val ADHD_DOT_COUNT = 4

internal fun adhdActiveDot(tapCount: Int): Int = Math.floorMod(tapCount, ADHD_DOT_COUNT)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ADHDCooldownScreen(
    onBack: () -> Unit = {}
) {
    var count by remember { mutableStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.adhd_cooldown)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = stringResource(R.string.disengage_hyperfocus),
                style = MaterialTheme.typography.headlineMedium
            )
            Spacer(modifier = Modifier.height(32.dp))
            Text(
                text = stringResource(R.string.adhd_instruction),
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(32.dp))

            val activeDot = adhdActiveDot(count)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(ADHD_DOT_COUNT) { idx ->
                    val dotLabel = stringResource(R.string.adhd_dot_label, idx + 1)
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .semantics {
                                role = Role.Button
                                contentDescription = dotLabel
                                selected = idx == activeDot
                            }
                            .clickable { count++ },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "●",
                            style = MaterialTheme.typography.displaySmall,
                            color = when {
                                idx < activeDot -> MaterialTheme.colorScheme.primary
                                idx == activeDot -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.adhd_step, activeDot + 1),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
