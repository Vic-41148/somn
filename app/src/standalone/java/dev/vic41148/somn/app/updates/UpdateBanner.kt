package dev.vic41148.somn.app.updates

import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.app.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

/**
 * First meaningful release-note lines with markdown syntax stripped: headings,
 * bullets and inline code/bold markers never render raw in the banner, and
 * blank lines are skipped instead of eating the 2-line preview budget.
 */
internal fun releaseNotesPreview(notes: String): String =
    notes.lineSequence()
        .map { line ->
            line.trim()
                .trimStart('#')
                .trim()
                .removePrefix("- ")
                .removePrefix("* ")
                .removePrefix("+ ")
                .replace("**", "")
                .replace("`", "")
                .trim()
        }
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString(" ")
        .take(140)

/**
 * Dismissible card shown under the Home header when a newer release was found. Update runs the full
 * guarded flow (backup first, checksum-verified download, system installer), stringResource(R.string.update_later) hides the
 * card for this session.
 */
@Composable
fun UpdateBanner(
    onOpenUpdates: () -> Unit,
    onGoToBackup: () -> Unit = onOpenUpdates,
    viewModel: UpdateBannerViewModel = hiltViewModel()
) {
    val staged by viewModel.staged.collectAsState()
    val visible by viewModel.visible.collectAsState()
    val phase by viewModel.phase.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val error by viewModel.error.collectAsState()
    val showInterstitial by viewModel.showBackupInterstitial.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(error) {
        error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    if (visible && staged.isPresent) {
        OutlinedCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = stringResource(R.string.update_available, staged.versionName),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = releaseNotesPreview(staged.notes)
                        .ifEmpty { stringResource(R.string.update_ready) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when (phase) {
                    UpdateBannerViewModel.DownloadPhase.BackingUp -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.update_backing_up), style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    UpdateBannerViewModel.DownloadPhase.Downloading -> {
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
                        Text(stringResource(R.string.update_downloading), style = MaterialTheme.typography.bodySmall)
                    }

                    UpdateBannerViewModel.DownloadPhase.Idle -> {}
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.requestUpdate(staged) },
                        enabled = phase == UpdateBannerViewModel.DownloadPhase.Idle,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.update_backup_then))
                    }
                    TextButton(onClick = { viewModel.dismiss() }) {
                        Text(stringResource(R.string.update_later))
                    }
                }
            }
        }
    }

    if (showInterstitial) {
        AlertDialog(
            onDismissRequest = { viewModel.onInterstitialCancel() },
            title = { Text(stringResource(R.string.update_backup_title)) },
            text = {
                Text(
                    stringResource(R.string.update_backup_message)
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.onInterstitialSetup(); onGoToBackup() }) {
                    Text(stringResource(R.string.update_setup_backup))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onInterstitialContinue() }) {
                    Text(stringResource(R.string.update_continue))
                }
            }
        )
    }

    SnackbarHost(hostState = snackbarHostState)
}