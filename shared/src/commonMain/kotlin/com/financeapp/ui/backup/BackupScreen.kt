package com.financeapp.ui.backup

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.chooseOpenPath
import com.financeapp.chooseSavePath
import com.financeapp.SaveOutcome
import com.financeapp.domain.model.ExportFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    viewModel: BackupViewModel,
    onBack: () -> Unit,
    onSaveFile: (content: String, filename: String) -> SaveOutcome,
    onQuitApp: () -> Unit = {},
    onBusyChange: (Boolean) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    var restorePath by remember { mutableStateOf<String?>(null) }

    // The password dialog is a separate window with no main-window activity, and a backup can take
    // a while: hold off the idle auto-lock meanwhile so the vault isn't locked mid-task.
    val busy = restorePath != null || uiState.isExporting
    DisposableEffect(busy) {
        if (busy) onBusyChange(true)
        onDispose { if (busy) onBusyChange(false) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backup & Export") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (uiState.fullBackupAvailable) {
                FullBackupCard(
                    isWorking = uiState.isExporting,
                    restorePending = uiState.restorePending,
                    onBackup = {
                        chooseSavePath("Save Backup", "financeapp-${todayStamp()}.fabackup")
                            ?.let { viewModel.createFullBackup(backupPathWithExtension(it)) }
                    },
                    onRestore = { chooseOpenPath("Choose a FinanceApp Backup", "fabackup")?.let { restorePath = it } },
                    onQuitApp = onQuitApp
                )
            }

            // Export format selector
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "Export Format",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ExportFormat.entries.forEach { format ->
                            FilterChip(
                                selected = uiState.selectedFormat == format,
                                onClick = { viewModel.setExportFormat(format) },
                                label = { Text(format.displayName) }
                            )
                        }
                    }
                }
            }

            // Export options
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "Export Data",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    ExportButton(
                        text = "Export Transactions",
                        icon = Icons.AutoMirrored.Filled.List,
                        isLoading = uiState.isExporting,
                        onClick = {
                            viewModel.exportTransactions { content, filename ->
                                onSaveFile(content, filename)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    ExportButton(
                        text = "Export Accounts",
                        icon = Icons.Default.Home,
                        isLoading = uiState.isExporting,
                        onClick = {
                            viewModel.exportAccounts { content, filename ->
                                onSaveFile(content, filename)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    ExportButton(
                        text = "Export Categories",
                        icon = Icons.Default.Settings,
                        isLoading = uiState.isExporting,
                        onClick = {
                            viewModel.exportCategories { content, filename ->
                                onSaveFile(content, filename)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    ExportButton(
                        text = "Export Budgets",
                        icon = Icons.Default.Star,
                        isLoading = uiState.isExporting,
                        onClick = {
                            viewModel.exportBudgets { content, filename ->
                                onSaveFile(content, filename)
                            }
                        }
                    )
                }
            }

            // Result message
            uiState.lastResult?.let { result ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (result.success)
                            MaterialTheme.colorScheme.primaryContainer
                        else
                            MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (result.success) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = null,
                            tint = if (result.success)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            result.message,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.clearResult() }) {
                            Icon(Icons.Default.Close, "Dismiss")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // Info text
            Text(
                "Exports are plain, unencrypted files for spreadsheets and other apps. " +
                "Use a full backup to keep a complete, encrypted copy you can restore.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    restorePath?.let { path ->
        RestorePasswordDialog(
            fileName = path.substringAfterLast('/').substringAfterLast('\\'),
            onDismiss = { restorePath = null },
            onConfirm = { password ->
                restorePath = null
                viewModel.restoreFromBackup(path, password)
            }
        )
    }
}

@Composable
private fun ExportButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth()
) {
    OutlinedButton(
        onClick = onClick,
        enabled = !isLoading,
        modifier = modifier
    ) {
        Icon(icon, contentDescription = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(text)
        if (isLoading) {
            Spacer(modifier = Modifier.width(8.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
            )
        }
    }
}

private fun todayStamp(): String = java.time.LocalDate.now().toString()

@Composable
private fun FullBackupCard(
    isWorking: Boolean,
    restorePending: Boolean,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onQuitApp: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Full Backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "A complete, encrypted copy of everything in FinanceApp. It opens with your current " +
                    "master password (or recovery key), so keep a note of which password it uses.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (restorePending) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "A restore is ready. Quit and reopen FinanceApp to finish, then unlock with " +
                                "the backup's password. Changes made before quitting won't be kept.",
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(12.dp))
                        Button(onClick = onQuitApp) { Text("Quit Now") }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExportButton(
                    text = "Create Backup…",
                    icon = Icons.Default.Lock,
                    isLoading = isWorking,
                    onClick = onBackup,
                    modifier = Modifier.weight(1f)
                )
                ExportButton(
                    text = "Restore from Backup…",
                    icon = Icons.Default.Refresh,
                    isLoading = isWorking,
                    onClick = onRestore,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun RestorePasswordDialog(
    fileName: String,
    onDismiss: () -> Unit,
    onConfirm: (CharArray) -> Unit
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore from Backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Restoring \"$fileName\" replaces ALL current data when FinanceApp next starts. " +
                        "Your current data is kept in a pre-restore folder inside ~/.financeapp, not deleted."
                )
                Text("Enter the master password that was in use when this backup was made, or that time's recovery key.")
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Backup's master password or recovery key") },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(password.toCharArray()) }, enabled = password.isNotEmpty()) {
                Text("Check & Restore")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * [chosen] with the .fabackup extension the restore dialog looks for. The save dialog only asked about
 * replacing the name as typed, so a changed name never lands on an existing file.
 */
internal fun backupPathWithExtension(chosen: String, exists: (String) -> Boolean = { java.io.File(it).exists() }): String {
    if (chosen.endsWith(".fabackup", ignoreCase = true)) return chosen
    return generateSequence(1) { it + 1 }
        .map { if (it == 1) "$chosen.fabackup" else "$chosen ($it).fabackup" }
        .first { !exists(it) }
}
