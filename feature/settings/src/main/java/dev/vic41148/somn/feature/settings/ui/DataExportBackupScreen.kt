package dev.vic41148.somn.feature.settings.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.vic41148.somn.feature.settings.SettingsViewModel

/** F-R7: relaunches the app process so Room reopens the restored database from scratch. */
private fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    if (intent != null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
    }
    Runtime.getRuntime().exit(0)
}

/**
 * Sub-screen behind Settings -> "Data Export & Backup". The export/backup/import group hit 10+
 * rows, so it moved out of the Settings list (which is now sections under light label headers)
 * and onto its own pushed screen with a back arrow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataExportBackupScreen(
    onBack: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val exportStatus by viewModel.exportStatus.collectAsState()
    val importStatus by viewModel.importStatus.collectAsState()
    val importWarnings by viewModel.importWarnings.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(exportStatus) {
        exportStatus?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearExportStatus()
        }
    }
    // Recovery key and passphrase fields live here: no screenshots or switcher thumbnail.
    dev.vic41148.somn.core.ui.components.SecureScreen(enabled = true)
    LaunchedEffect(importStatus) {
        importStatus?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearImportStatus()
        }
    }
    // F-R9: importer warnings the snackbar summary cannot carry, capped at the first 20.
    if (importWarnings.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { viewModel.clearImportWarnings() },
            title = { Text(stringResource(dev.vic41148.somn.feature.settings.R.string.import_warnings_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    importWarnings.take(20).forEachIndexed { index, warning ->
                        if (index > 0) Spacer(modifier = Modifier.height(8.dp))
                        Text(text = warning, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.clearImportWarnings() }) {
                    Text(stringResource(dev.vic41148.somn.feature.settings.R.string.import_warnings_ok))
                }
            }
        )
    }

    val saveKeyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> if (uri != null) viewModel.saveRecoveryKeyToFile(context, uri) }

    // F-R2: where the pre-restore safety copy goes when no backup folder is usable.
    val safetyCopyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) viewModel.onSafetyCopyDestinationChosen(uri, context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Data Export & Backup") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = settingsText("Back"))
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { scaffoldPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(scaffoldPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
        ) {
            SettingSection(title = "Backup") {
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        // A document provider may refuse to persist the grant (some cloud providers
                        // only offer transient access). Failing here must not crash the screen or
                        // silently swallow the choice - surface an error so the user knows the
                        // picked directory will not survive a restart.
                        try {
                            context.contentResolver.takePersistableUriPermission(uri, flags)
                        } catch (e: SecurityException) {
                            viewModel.updateBackupUriError(
                                "The chosen directory grants only temporary access. Pick a directory from a provider that supports persistent access"
                            )
                            return@rememberLauncherForActivityResult
                        }
                        viewModel.updateBackupUri(uri.toString())
                    }
                }

                Text(
                    text = "Backup Directory",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = { launcher.launch(null) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (settings.backupUri != null) "Change Directory" else "Select Backup Directory")
                }
                // Say plainly what lands in the folder: without a recovery key the database
                // snapshot is an unencrypted copy, readable by anyone with folder access
                // (including a cloud-synced folder). This must be visible before picking one.
                Text(
                    text = if (settings.backupPassphraseSet) {
                        "Backups written to this folder are encrypted with your recovery key."
                    } else {
                        "No recovery key is set: backups written to this folder are " +
                            "UNENCRYPTED, and anyone who can access the folder can read your " +
                            "sleep data. Set a recovery key below to encrypt them."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (settings.backupPassphraseSet) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.padding(top = 4.dp)
                )
                settings.backupDirectoryError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                // Legacy plaintext file (F-R1): current code never writes or deletes it,
                // so the user is warned and left to move or delete it themselves.
                if (settings.legacyPlaintextBackupPresent) {
                    Text(
                        text = "This folder still holds an older unencrypted backup " +
                            "(sleep_tracker.db). Somn keeps that file untouched and will " +
                            "not delete it. Move or delete it yourself if you do not need it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                // 1.12: automatic backups used to fail silently - a revoked folder grant
                // looked exactly like a healthy backup. Say when the last one landed,
                // and when the streak is broken say so with the last error attached.
                val formattedLastBackup = remember(settings.lastBackupSuccessMillis) {
                    settings.lastBackupSuccessMillis?.let { millis ->
                        java.time.format.DateTimeFormatter
                            .ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM)
                            .format(
                                java.time.Instant.ofEpochMilli(millis)
                                    .atZone(java.time.ZoneId.systemDefault())
                            )
                    }
                }
                if (formattedLastBackup != null) {
                    Text(
                        text = stringResource(
                            dev.vic41148.somn.feature.settings.R.string.last_backup_success,
                            formattedLastBackup
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (settings.lastBackupError != null && settings.consecutiveBackupFailures > 0) {
                    Text(
                        text = stringResource(
                            dev.vic41148.somn.feature.settings.R.string.last_backup_error,
                            settings.consecutiveBackupFailures,
                            settings.lastBackupError ?: ""
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                } else if (settings.lastBackupSuccessMillis == null && settings.backupUri != null) {
                    Text(
                        text = stringResource(dev.vic41148.somn.feature.settings.R.string.last_backup_never),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (settings.backupUri != null) {
                    Text(
                        text = "Auto-backup runs on alarm dismiss",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Button(
                        onClick = { viewModel.performManualBackup() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Backup Now")
                    }
                }
            }

            SettingSection(title = "Recovery Key") {
                Text(
                    text = if (settings.backupPassphraseSet) {
                        "Your recovery key encrypts the backups"
                    } else {
                        "You set no recovery key. Backups in your chosen folder are " +
                            "unencrypted copies — anyone with access to that folder can read " +
                            "your sleep data — and off-site (NAS) sync stays off, because an " +
                            "upload under a device-bound key is not a backup when it dies " +
                            "with the phone. Generate a key to encrypt local backups and " +
                            "enable NAS sync."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (settings.backupPassphraseSet) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
                )

                var confirmReplaceKey by rememberSaveable { mutableStateOf(false) }
                Button(
                    onClick = {
                        // Replacing a key orphans every backup written under the old one, so make the
                        // destructive case an explicit second step.
                        if (settings.backupPassphraseSet) confirmReplaceKey = true
                        else viewModel.generateRecoveryKey()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Text(if (settings.backupPassphraseSet) "Replace Recovery Key" else "Generate Recovery Key")
                }

                // Re-enter an existing key (F-R1) instead of generating a new one that
                // would orphan the encrypted backups written under the old key. The key
                // is only saved after it opens a backup the user picks to verify against.
                if (!settings.backupPassphraseSet) {
                    var showExistingKeyDialog by rememberSaveable { mutableStateOf(false) }
                    var existingKeyInput by rememberSaveable { mutableStateOf("") }
                    val verifyBackupLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        if (uri != null) {
                            viewModel.adoptExistingRecoveryKey(uri, existingKeyInput)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { showExistingKeyDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors()
                    ) {
                        Text("I already have a recovery key")
                    }
                    if (showExistingKeyDialog) {
                        AlertDialog(
                            onDismissRequest = { showExistingKeyDialog = false },
                            title = { Text("I already have a recovery key") },
                            text = {
                                Column {
                                    Text(
                                        "Enter your existing recovery key, then choose an " +
                                            "encrypted backup to verify it against. Future " +
                                            "backups in your folder will be encrypted with " +
                                            "this key."
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    OutlinedTextField(
                                        value = existingKeyInput,
                                        onValueChange = { existingKeyInput = it },
                                        label = { Text("Recovery key") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation()
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        showExistingKeyDialog = false
                                        verifyBackupLauncher.launch(arrayOf("*/*"))
                                    },
                                    enabled = existingKeyInput.isNotBlank()
                                ) { Text("Choose a backup to verify…") }
                            },
                            dismissButton = {
                                TextButton(onClick = { showExistingKeyDialog = false }) { Text("Cancel") }
                            }
                        )
                    }
                }

                if (confirmReplaceKey) {
                    AlertDialog(
                        onDismissRequest = { confirmReplaceKey = false },
                        title = { Text("Replace recovery key?") },
                        text = {
                            Text(
                                "You can open the existing backups only with the current key. " +
                                    "Keep the key somewhere safe. Without the key you lose access to the backups."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmReplaceKey = false
                                viewModel.generateRecoveryKey()
                            }) { Text("Replace") }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmReplaceKey = false }) { Text("Cancel") }
                        }
                    )
                }

                val newRecoveryKey by viewModel.newRecoveryKey.collectAsState()
                newRecoveryKey?.let { key ->
                    AlertDialog(
                        onDismissRequest = { viewModel.dismissRecoveryKey() },
                        title = { Text("Save your recovery key") },
                        text = {
                            Column {
                                Text(
                                    "You see this key once. Without the key you cannot open an encrypted backup. " +
                                        "We cannot open it either."
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                SelectionContainer {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { viewModel.confirmRecoveryKey() }) {
                                Text("I saved it")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                saveKeyLauncher.launch("somn-recovery-key.txt")
                            }) {
                                Text("Save to file…")
                            }
                        }
                    )
                }
            }

            SettingSection(title = "Restore") {
                var pendingRestoreUriString by rememberSaveable { mutableStateOf<String?>(null) }
                val restoreLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> if (uri != null) pendingRestoreUriString = uri.toString() }

                Text(
                    text = "Replace the sleep data on this device with the contents of a backup file. " +
                        "Settings are not restored. Sessions recorded after that backup are " +
                        "discarded, so a copy of the current data is saved first. The app " +
                        "re-arms the restored alarms automatically on the next app start.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
                Button(
                    onClick = { restoreLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Text("Restore From Backup File")
                }

                // P2-19: the last restore failure stays on screen (the snackbar alone
                // vanished before users could read why the restore was rejected).
                val lastRestoreError by viewModel.lastRestoreError.collectAsState()
                if (!lastRestoreError.isNullOrBlank()) {
                    Text(
                        text = lastRestoreError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                pendingRestoreUriString?.let { uriStr ->
                    val uri = android.net.Uri.parse(uriStr)
                    var passphrase by rememberSaveable(uriStr) { mutableStateOf("") }
                    AlertDialog(
                        onDismissRequest = { pendingRestoreUriString = null },
                        title = { Text("Restore database?") },
                        text = {
                            Column {
                                Text(
                                    "This replaces all sleep data on this device. Sessions recorded " +
                                        "after this backup will be lost. A portable copy of your current " +
                                        "data is saved automatically first. Enter your recovery key if " +
                                        "the backup is encrypted; leave it blank for a plaintext backup."
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                OutlinedTextField(
                                    value = passphrase,
                                    onValueChange = { passphrase = it },
                                    label = { Text("Recovery key") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation()
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                viewModel.restoreDatabase(uri, passphrase.ifBlank { null }, context = context)
                                pendingRestoreUriString = null
                            }) { Text("Restore") }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingRestoreUriString = null }) { Text("Cancel") }
                        }
                    )
                }

                // Safety-copy destination (F-R2): the restore paused because there is data
                // to lose and nowhere reachable to save the safety copy. Nothing was
                // restored yet; picking a file retries, cancelling abandons the restore.
                val needsSafetyCopyDestination by viewModel.needsSafetyCopyDestination.collectAsState()
                if (needsSafetyCopyDestination) {
                    AlertDialog(
                        onDismissRequest = { viewModel.cancelPendingRestore() },
                        title = { Text("Save a copy of your current data first") },
                        text = {
                            Text(
                                "Restoring this backup would replace the sleep data now on " +
                                    "this device. Somn has no reachable place to save a " +
                                    "safety copy yet, so nothing has been restored. Choose a " +
                                    "file for the safety copy, or cancel the restore."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                safetyCopyLauncher.launch(
                                    if (settings.backupPassphraseSet) {
                                        "somn-pre-restore.db.enc"
                                    } else {
                                        "somn-pre-restore.db"
                                    }
                                )
                            }) { Text("Choose where to save it…") }
                        },
                        dismissButton = {
                            TextButton(onClick = { viewModel.cancelPendingRestore() }) {
                                Text("Cancel restore")
                            }
                        }
                    )
                }

                // Adopt-key offer (F-R4): the backup just opened with a key this install
                // does not hold yet. Adopting it keeps future backups encrypted under
                // the same key instead of falling back to plaintext.
                val adoptRestoreKey by viewModel.adoptRestoreKeyOffer.collectAsState()
                if (adoptRestoreKey != null) {
                    AlertDialog(
                        onDismissRequest = { viewModel.dismissAdoptRestoreKey() },
                        title = { Text("Use this recovery key?") },
                        text = {
                            Text(
                                "This backup opened with a recovery key. Use the same key " +
                                    "for future backups, so they stay encrypted with the key " +
                                    "you already hold?"
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { viewModel.confirmAdoptRestoreKey() }) {
                                Text("Use this key")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { viewModel.dismissAdoptRestoreKey() }) {
                                Text("Not now")
                            }
                        }
                    )
                }

                // Forced restart (F-R7): Room was closed for the swap, so the process
                // relaunches instead of asking the user to close Somn by hand. Shown
                // after the adopt-key offer so that choice is not lost behind it.
                val restartRequired by viewModel.restartRequired.collectAsState()
                if (restartRequired && adoptRestoreKey == null) {
                    AlertDialog(
                        onDismissRequest = { /* forced restart: no dismissing this */ },
                        title = { Text("Restart Somn") },
                        text = {
                            Text(
                                "Somn must restart now so your data loads safely. " +
                                    "Please restart instead of continuing here."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { restartApp(context) }) {
                                Text("Restart now")
                            }
                        }
                    )
                }
            }

            SettingSection(title = "Export & Import") {
                val csvLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("text/csv")
                ) { uri ->
                    if (uri != null) {
                        viewModel.exportCsvTo(context, uri)
                    }
                }
                Button(
                    onClick = { csvLauncher.launch("sleep_data_export.csv") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Export All Data (CSV)")
                }

                Spacer(modifier = Modifier.height(8.dp))

                val zipLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/zip")
                ) { uri ->
                    if (uri != null) {
                        viewModel.exportAllDataZipTo(context, uri)
                    }
                }
                Button(
                    onClick = { zipLauncher.launch("somn_export.zip") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Export All Data (JSON + CSV, .zip)")
                }

                Spacer(modifier = Modifier.height(8.dp))

                val clinicianZipLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/zip")
                ) { uri ->
                    if (uri != null) {
                        viewModel.exportClinicianZipTo(context, uri)
                    }
                }
                Button(
                    onClick = { clinicianZipLauncher.launch("somn-clinician-packet.zip") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(dev.vic41148.somn.feature.settings.R.string.clinician_zip_action))
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Import from Sleep as Android",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Best effort import. Sleep as Android documents no official export format, " +
                        "so cycle and biological context, sleep stages, and audio events do not transfer.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))

                val importLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        viewModel.importSleepAsAndroidFile(context, uri)
                    }
                }
                Button(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Text("Select sleep-export.csv")
                }
            }
        }
    }
}