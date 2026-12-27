package com.financeapp.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financeapp.ui.alerts.AlertsViewModel
import com.financeapp.ui.fileimport.WatchedFolderViewModel
import com.financeapp.ui.theme.ThemeMode
import com.financeapp.ui.components.branding.AboutDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    currentThemeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onBack: () -> Unit,
    alertsViewModel: AlertsViewModel? = null,
    csvLayoutsViewModel: CsvLayoutsViewModel? = null,
    watchedFolderViewModel: WatchedFolderViewModel? = null,
    onPickFolder: () -> String? = { null }
) {
    var showAlertSettings by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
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
        ) {
            ListItem(
                headlineContent = { Text("Theme") },
                supportingContent = {
                    Text(
                        when (currentThemeMode) {
                            ThemeMode.SYSTEM -> "System default"
                            ThemeMode.LIGHT -> "Light"
                            ThemeMode.DARK -> "Dark"
                        }
                    )
                },
                modifier = Modifier.clickable { showThemeDialog = true }
            )
            HorizontalDivider()

            if (alertsViewModel != null) {
                ListItem(
                    headlineContent = { Text("Alert settings") },
                    supportingContent = { Text("Low-balance threshold for each account") },
                    modifier = Modifier.clickable { showAlertSettings = true }
                )
                HorizontalDivider()
            }

            if (csvLayoutsViewModel != null) {
                CsvLayoutsSection(csvLayoutsViewModel)
                HorizontalDivider()
            }

            if (watchedFolderViewModel != null) {
                val watched by watchedFolderViewModel.uiState.collectAsState()
                WatchedFolderSection(
                    state = watched,
                    onChoose = { onPickFolder()?.let(watchedFolderViewModel::chooseFolder) },
                    onTurnOff = watchedFolderViewModel::turnOff
                )
                HorizontalDivider()
            }

            ListItem(
                headlineContent = { Text("About") },
                supportingContent = { Text("Version and app information") },
                modifier = Modifier.clickable { showAboutDialog = true }
            )
            HorizontalDivider()
        }
    }

    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text("Theme") },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onThemeModeChange(mode)
                                    showThemeDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = mode == currentThemeMode,
                                onClick = {
                                    onThemeModeChange(mode)
                                    showThemeDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                when (mode) {
                                    ThemeMode.SYSTEM -> "System default"
                                    ThemeMode.LIGHT -> "Light"
                                    ThemeMode.DARK -> "Dark"
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemeDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showAlertSettings && alertsViewModel != null) {
        AlertSettingsDialog(alertsViewModel, onDismiss = { showAlertSettings = false })
    }

    if (showAboutDialog) {
        AboutDialog(onDismiss = { showAboutDialog = false })
    }
}

/** Saved CSV column layouts, one per account and header row, each with a delete button. */
@Composable
private fun CsvLayoutsSection(viewModel: CsvLayoutsViewModel) {
    val items by viewModel.items.collectAsState()
    ListItem(
        headlineContent = { Text("Saved CSV layouts") },
        supportingContent = {
            Text(
                if (items.isEmpty()) "None yet. The columns you choose for a CSV file are saved for its account when the import finishes."
                else "The columns chosen for each account's CSV files. Delete one to choose the columns again next time."
            )
        }
    )
    items.forEach { item ->
        ListItem(
            headlineContent = { Text(item.title) },
            supportingContent = { Text(item.columns) },
            trailingContent = {
                IconButton(onClick = { viewModel.delete(item.id) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete CSV layout for ${item.title}")
                }
            },
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}
