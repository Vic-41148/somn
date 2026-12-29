package dev.vic41148.somn.feature.settings.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.data.diagnostics.SensingDiagnosticLogStore
import dev.vic41148.somn.feature.settings.R

/**
 * User-initiated export for app-private shadow sensing diagnostics (v0.2.9).
 * Needed on non-debuggable `.nightly` builds where `run-as` is blocked.
 * Contains zero audio, clips, personal notes, or recovery keys.
 */
@Composable
fun DiagnosticLogRow(context: Context) {
    var status by remember { mutableStateOf<String?>(null) }
    val emptyText = stringResource(R.string.diagnostic_log_empty)
    val exportedText = stringResource(R.string.diagnostic_log_exported)
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val log = SensingDiagnosticLogStore.readAll(context)
            if (log == null) {
                status = emptyText
            } else {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(log.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("Cannot open file")
                    status = exportedText
                }.onFailure { err ->
                    status = context.getString(R.string.diagnostic_log_export_failed, err.message ?: "error")
                }
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.diagnostic_log_title),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = stringResource(R.string.diagnostic_log_body),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                if (!SensingDiagnosticLogStore.hasLogs(context)) {
                    status = emptyText
                } else {
                    exportLauncher.launch("somn-sensing-diagnostics.jsonl")
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.diagnostic_log_export))
        }
        status?.let {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
