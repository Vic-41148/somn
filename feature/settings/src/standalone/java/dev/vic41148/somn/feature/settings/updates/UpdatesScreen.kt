package dev.vic41148.somn.feature.settings.updates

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
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.core.domain.model.ReleaseInfo

/**
 * Full-screen release history. Lists every published release newest-first and highlights the
 * installed version. Older releases are informational only: there is deliberately no downgrade
 * action here, because downgrading requires uninstalling, which would delete the app-private
 * backup the flow relied on (see UpdateBackupStore).
 */
@Composable
fun UpdatesScreen(
    onBack: () -> Unit,
    onNavigateToBackupSetup: () -> Unit = {},
    viewModel: UpdatesViewModel = hiltViewModel()
) {
    val history by viewModel.history.collectAsState()
    val currentVersionName by viewModel.currentVersionName.collectAsState()
    val historyLoading by viewModel.historyLoading.collectAsState()
    val historyError by viewModel.historyError.collectAsState()
    val staged by viewModel.staged.collectAsState()
    val phase by viewModel.phase.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val showInterstitial by viewModel.showBackupInterstitial.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()

    LaunchedEffect(Unit) { viewModel.loadHistory() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Version History",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            text = "Installed: Somn ${currentVersionName}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (staged.isPresent) {
            OutlinedCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Somn ${staged.versionName} is ready to install",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (phase is UpdatesViewModel.Phase.Downloading) {
                        val pair = progress
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            progress = {
                                if (pair != null && pair.second > 0L) {
                                    pair.first.toFloat() / pair.second.toFloat()
                                } else {
                                    0f
                                }
                            }
                        )
                    }
                    if (phase is UpdatesViewModel.Phase.Error) {
                        Text(
                            text = (phase as UpdatesViewModel.Phase.Error).message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (statusMessage != null) {
                        Text(
                            text = statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Button(
                        onClick = { viewModel.requestUpdate(staged) },
                        enabled = phase is UpdatesViewModel.Phase.Idle ||
                            phase is UpdatesViewModel.Phase.Error,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Backup then Update")
                    }
                }
            }
        }

        if (showInterstitial) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { viewModel.onBackupInterstitialCancel() },
                title = { Text("Back up your data first") },
                text = {
                    Text(
                        "Updating wipes nothing, but if the new version has a problem you'll want " +
                            "your data safe before you tap Update. You haven't configured NAS Sync or a " +
                            "recovery passphrase yet. A backup will still be created automatically either " +
                            "way."
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { viewModel.onBackupInterstitialSetup(onNavigateToBackupSetup) }
                    ) {
                        Text("Set Up Backup")
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { viewModel.onBackupInterstitialContinue() }
                    ) {
                        Text("Continue Anyway")
                    }
                }
            )
        }

        // Version list
        when {
            historyLoading && history.isEmpty() -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("Loading releases...")
                }
            }

            historyError != null && history.isEmpty() -> {
                Text(
                    text = historyError ?: "Could not load release history.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = { viewModel.loadHistory() }) { Text("Retry") }
            }

            else -> {
                for (release in history) {
                    ReleaseHistoryRow(
                        release = release,
                        isCurrent = release.versionName == currentVersionName,
                        isStaged = release.tag == staged.tag
                    )
                }
            }
        }
    }

}

@Composable
private fun ReleaseHistoryRow(
    release: ReleaseInfo,
    isCurrent: Boolean,
    isStaged: Boolean
) {
    OutlinedCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = release.versionName + if (release.isPrerelease) " (pre-release)" else "",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        isCurrent -> "Installed"
                        isStaged -> "Update ready"
                        else -> release.publishedAt ?: release.tag
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}