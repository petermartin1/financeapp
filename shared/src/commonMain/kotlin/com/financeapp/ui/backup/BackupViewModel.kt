package com.financeapp.ui.backup

import com.financeapp.SaveOutcome
import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.data.backup.BackupException
import com.financeapp.data.backup.ExportRepository
import com.financeapp.data.backup.FullBackup
import com.financeapp.domain.model.BackupResult
import com.financeapp.domain.model.ExportFormat
import com.financeapp.domain.model.ExportOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BackupViewModel(
    private val exportRepository: ExportRepository,
    private val fullBackup: FullBackup? = null
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(
        BackupUiState(
            fullBackupAvailable = fullBackup != null,
            restorePending = fullBackup?.isRestorePending() == true
        )
    )
    val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()

    private val _exportContent = MutableStateFlow<String?>(null)
    val exportContent: StateFlow<String?> = _exportContent.asStateFlow()

    fun setExportFormat(format: ExportFormat) {
        _uiState.value = _uiState.value.copy(selectedFormat = format)
    }

    /**
     * Builds the export, hands it to [save] (the save dialog), and only then reports the result:
     * a cancelled dialog reports nothing and a failed write reports a failure (TODO 0.51). The
     * export stays busy while the dialog is open so the idle auto-lock holds off.
     */
    private fun performExport(
        itemName: String,
        filename: String,
        exportAction: () -> Pair<String, Int>,
        save: (String, String) -> SaveOutcome
    ) {
        _uiState.value = _uiState.value.copy(isExporting = true, lastResult = null)

        scope.launch {
            val result = try {
                val (content, count) = withContext(Dispatchers.IO) {
                    exportAction()
                }
                when (save(content, filename)) {
                    SaveOutcome.SAVED -> BackupResult(
                        success = true,
                        message = "Exported $count $itemName",
                        recordCount = count
                    )
                    SaveOutcome.CANCELLED -> null
                    SaveOutcome.FAILED -> BackupResult(
                        success = false,
                        message = "Export failed: the file could not be saved"
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                BackupResult(success = false, message = "Export failed. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check that the destination is writable and try again.")}")
            }
            _uiState.value = _uiState.value.copy(isExporting = false, lastResult = result)
        }
    }

    fun exportTransactions(save: (String, String) -> SaveOutcome) {
        val state = _uiState.value
        val options = ExportOptions(format = state.selectedFormat, accountId = null)
        performExport(
            itemName = "transactions",
            filename = "transactions.${state.selectedFormat.extension}",
            exportAction = { exportRepository.exportTransactions(options) },
            save = save
        )
    }

    fun exportAccounts(save: (String, String) -> SaveOutcome) {
        performExport(
            itemName = "accounts",
            filename = "accounts.csv",
            exportAction = { exportRepository.exportAccounts() },
            save = save
        )
    }

    fun exportCategories(save: (String, String) -> SaveOutcome) {
        performExport(
            itemName = "categories",
            filename = "categories.csv",
            exportAction = { exportRepository.exportCategories() },
            save = save
        )
    }

    fun exportBudgets(save: (String, String) -> SaveOutcome) {
        performExport(
            itemName = "budget entries",
            filename = "budgets.csv",
            exportAction = { exportRepository.exportBudgets() },
            save = save
        )
    }

    /** Writes a complete encrypted backup (M15) to [targetPath]. */
    fun createFullBackup(targetPath: String) {
        val backup = fullBackup ?: return
        runFullBackupTask("Backup failed") {
            backup.createBackup(targetPath)
            BackupResult(success = true, filePath = targetPath, message = "Backup saved to $targetPath")
        }
    }

    /**
     * Checks the backup and [password] (the master password when the backup was made), then stages
     * it to replace all current data when the app next starts.
     */
    fun restoreFromBackup(sourcePath: String, password: CharArray) {
        val backup = fullBackup ?: return
        runFullBackupTask("Restore failed") {
            backup.stageRestore(sourcePath, password)
            _uiState.value = _uiState.value.copy(restorePending = true)
            BackupResult(success = true, message = "Restore is ready. Quit and reopen FinanceApp to finish.")
        }
    }

    private fun runFullBackupTask(failurePrefix: String, task: suspend () -> BackupResult) {
        _uiState.value = _uiState.value.copy(isExporting = true, lastResult = null)
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { task() }
            } catch (e: BackupException) {
                BackupResult(success = false, message = e.message.orEmpty())
            } catch (e: Exception) {
                BackupResult(success = false, message = "$failurePrefix. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check the file and try again.")}")
            }
            _uiState.value = _uiState.value.copy(isExporting = false, lastResult = result)
        }
    }

    fun clearResult() {
        _uiState.value = _uiState.value.copy(lastResult = null)
    }
}

data class BackupUiState(
    val selectedFormat: ExportFormat = ExportFormat.CSV,
    val isExporting: Boolean = false,
    val lastResult: BackupResult? = null,
    val fullBackupAvailable: Boolean = false,
    /** A restore is staged; the app must restart to finish it. */
    val restorePending: Boolean = false
)
