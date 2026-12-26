package dev.vic41148.somn.app.updates

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.app.R

/** Relaunches the app process so Room reopens the restored database from scratch. */
private fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    if (intent != null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
    }
    Runtime.getRuntime().exit(0)
}

/**
 * First-launch dialog after an update/reinstall: if the database is empty and a
 * pre-update snapshot exists, offer to restore it through the standard database
 * restore. Declining keeps the backup for a later launch; only a verified restore
 * deletes it and stops the prompt.
 */
@Composable
fun UpdateRestorePrompt(
    modifier: Modifier = Modifier,
    viewModel: UpdateRestoreViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val offer by viewModel.offer.collectAsState()
    val restoring by viewModel.restoring.collectAsState()
    val resultMessage by viewModel.resultMessage.collectAsState()
    val needsPassphrase by viewModel.needsPassphrase.collectAsState()
    val restartRequired by viewModel.restartRequired.collectAsState()

    LaunchedEffect(Unit) { viewModel.checkForBackup() }

    val currentOffer = offer
    if (currentOffer != null) {
        var enteredPassphrase by remember(currentOffer) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!restoring) viewModel.decline() },
            title = { Text(stringResource(R.string.update_restore_title)) },
            text = {
                if (restoring) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                } else {
                    Column {
                        Text(
                            stringResource(R.string.update_restore_message, currentOffer.name)
                        )
                        resultMessage?.let { errorText ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = errorText,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.error
                            )
                        }
                        if (needsPassphrase) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(stringResource(R.string.update_restore_encrypted_hint))
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedTextField(
                                value = enteredPassphrase,
                                onValueChange = { enteredPassphrase = it },
                                label = { Text(stringResource(R.string.update_restore_key_label)) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation()
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.restore(
                            currentOffer,
                            enteredPassphrase.ifBlank { null }
                        )
                    },
                    enabled = !restoring
                ) {
                    Text(stringResource(R.string.update_restore_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.decline() }, enabled = !restoring) {
                    Text(stringResource(R.string.update_later))
                }
            }
        )
    } else {
        resultMessage?.let { message ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissResult() },
                title = { Text(message) },
                confirmButton = {
                    if (restartRequired) {
                        TextButton(onClick = { restartApp(context) }) {
                            Text(stringResource(R.string.update_restore_restart_action))
                        }
                    } else {
                        TextButton(onClick = { viewModel.dismissResult() }) { Text("OK") }
                    }
                }
            )
        }
    }
}
