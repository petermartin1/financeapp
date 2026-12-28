package com.financeapp.ui.fileimport

import com.financeapp.ui.components.formatCurrency
import java.util.Locale

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.financeapp.data.fileimport.CsvColumn
import com.financeapp.data.fileimport.CsvField
import com.financeapp.data.fileimport.CsvMappingState
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.ImportedTransaction
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.formatSplitRatio
import com.financeapp.domain.model.InvestmentAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
    viewModel: ImportViewModel,
    onBack: () -> Unit,
    onPickFile: ((String) -> Unit) -> Unit  // Platform-specific file picker
) {
    val uiState by viewModel.uiState.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import Transactions") },
                navigationIcon = {
                    IconButton(onClick = {
                        if (uiState.previewTransactions.isNotEmpty() || uiState.previewInvestmentTransactions.isNotEmpty() ||
                            uiState.previewSections.isNotEmpty() || uiState.csvMapping != null
                        ) {
                            viewModel.cancelPreview()
                        } else {
                            onBack()
                        }
                    }) {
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
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Account Selection
            Text("Select Account", style = MaterialTheme.typography.titleMedium)

            var accountExpanded by remember { mutableStateOf(false) }
            val selectedAccount = uiState.accounts.find { it.id == uiState.selectedAccountId }

            ExposedDropdownMenuBox(
                expanded = accountExpanded,
                onExpandedChange = { accountExpanded = it }
            ) {
                OutlinedTextField(
                    value = selectedAccount?.name ?: "Select an account",
                    onValueChange = {},
                    readOnly = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = accountExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                )

                ExposedDropdownMenu(
                    expanded = accountExpanded,
                    onDismissRequest = { accountExpanded = false }
                ) {
                    uiState.accounts.forEach { account ->
                        DropdownMenuItem(
                            text = { Text(account.name) },
                            onClick = {
                                viewModel.selectAccount(account.id)
                                accountExpanded = false
                            }
                        )
                    }
                }
            }

            // Format Selection
            Text("File Format", style = MaterialTheme.typography.titleMedium)

            var formatExpanded by remember { mutableStateOf(false) }

            ExposedDropdownMenuBox(
                expanded = formatExpanded,
                onExpandedChange = { formatExpanded = it }
            ) {
                OutlinedTextField(
                    value = uiState.selectedFormat.displayName,
                    onValueChange = {},
                    readOnly = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = formatExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                )

                ExposedDropdownMenu(
                    expanded = formatExpanded,
                    onDismissRequest = { formatExpanded = false }
                ) {
                    ImportFormat.entries.forEach { format ->
                        DropdownMenuItem(
                            text = { Text(format.displayName) },
                            onClick = {
                                viewModel.selectFormat(format)
                                formatExpanded = false
                            }
                        )
                    }
                }
            }

            // CSV: columns chosen from the file's own header row, with a live preview of the signs.
            uiState.csvMapping?.let { csv ->
                CsvMappingCard(
                    csv = csv,
                    previewRows = uiState.previewTransactions.take(CSV_PREVIEW_ROWS),
                    onColumn = viewModel::setCsvColumn,
                    onSplitDebitCredit = viewModel::setCsvSplitDebitCredit,
                    onDateFormat = viewModel::setCsvDateFormat,
                    onFlipSigns = viewModel::setCsvFlipSigns,
                    onConfirm = viewModel::confirmCsvLayout
                )
            }

            // Rows the parser couldn't read are reported, never dropped silently.
            if (uiState.previewSkippedRows > 0) {
                Text(
                    "${uiState.previewSkippedRows} row(s) in this file couldn't be read (bad date or amount) and will be skipped.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            // A file with several accounts: the user picks one, so accounts are never merged.
            if (uiState.previewSections.isNotEmpty()) {
                Text(
                    "This file has ${uiState.previewSections.size} accounts. Choose the one to import into " +
                        "${selectedAccount?.name ?: "the selected account"}:",
                    style = MaterialTheme.typography.bodyMedium
                )
                uiState.previewSections.forEachIndexed { index, section ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = uiState.selectedSectionIndex == index,
                            onClick = { viewModel.selectSection(index) },
                            role = Role.RadioButton
                        )
                    ) {
                        RadioButton(selected = uiState.selectedSectionIndex == index, onClick = null)
                        Text("${section.label} (${section.rowCount} transactions)")
                    }
                }
            }

            uiState.currencyMismatchError?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            uiState.accountMismatchWarning?.let { warning ->
                Text(warning, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            // Show preview or import button
            val previewCount = uiState.previewTransactions.size + uiState.previewInvestmentTransactions.size
            if (previewCount > 0) {
                // Preview mode
                Text("Preview ($previewCount transactions)", style = MaterialTheme.typography.titleMedium)
                if (uiState.selectedAccountId == null) {
                    Text(
                        "Choose the account above to import this file into.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (uiState.previewInvestmentTransactions.isNotEmpty()) {
                    Text(
                        "Brokerage statement: buys and sells update your holdings and lots, and every row " +
                            "updates the account's cash.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Card(modifier = Modifier.fillMaxWidth().height(300.dp)) {
                    LazyColumn(modifier = Modifier.padding(8.dp)) {
                        items(uiState.previewTransactions) { txn ->
                            TransactionPreviewItem(txn, uiState.allCategories)
                            HorizontalDivider()
                        }
                        items(uiState.previewInvestmentTransactions) { row ->
                            InvestmentPreviewItem(row)
                            HorizontalDivider()
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.cancelPreview() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = { viewModel.confirmImport() },
                        enabled = !uiState.isImporting && uiState.selectedAccountId != null && uiState.currencyMismatchError == null &&
                            uiState.csvMapping.let { it == null || (it.confirmed && it.mapping.isComplete) },
                        modifier = Modifier.weight(1f)
                    ) {
                        if (uiState.isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text("Import $previewCount")
                        }
                    }
                }
            } else if (uiState.previewSections.isNotEmpty() || uiState.csvMapping != null) {
                OutlinedButton(onClick = { viewModel.cancelPreview() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel")
                }
            } else {
                // Import Button
                Button(
                    onClick = {
                        onPickFile { content ->
                            viewModel.previewFile(content)
                        }
                    },
                    enabled = uiState.selectedAccountId != null && !uiState.isImporting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (uiState.isImporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Text("Select File to Preview")
                    }
                }
                Text(
                    "Or drop an $IMPORT_FILE_TYPES file anywhere on the window.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Results
            uiState.lastImportSummary?.let { summary ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                "Import Complete",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                "${summary.imported} imported, ${summary.duplicates} duplicates skipped" +
                                    if (summary.matchedScheduled > 0) ", ${summary.matchedScheduled} matched to scheduled entries" else "",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            // Each merge into an entry "Enter due" had posted, so none happens unseen (TODO 0.3).
                            for (merge in summary.merges) {
                                Text(
                                    "${merge.payeeName ?: "No payee"}: scheduled ${formatCurrency(merge.scheduledAmount)} " +
                                        "on ${formatMergeDate(merge.scheduledDate)}, bank ${formatCurrency(merge.bankAmount)} " +
                                        "on ${formatMergeDate(merge.bankDate)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            // QIF transfers linked or created, and any left uncategorized (TODO 0.13).
                            for (note in summary.transferNotes()) {
                                Text(note, style = MaterialTheme.typography.bodySmall)
                            }
                            // Brokerage rows that couldn't be applied, each with its reason (TODO 3.3).
                            for (problem in summary.notApplied) {
                                Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (summary.errors > 0) {
                                Text(
                                    "${summary.errors} errors",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }

            // Error
            uiState.error?.let { error ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            error,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // Help Text
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Supported formats:",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        "• OFX/QFX - Standard bank export format, including brokerage statements (buys, sells, dividends)\n" +
                        "• QIF - Quicken Interchange Format\n" +
                        "• CSV - Choose which column holds each field; the layout is remembered for the account",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // Payee Mapping Dialog
        when (uiState.payeeMappingStep) {
            PayeeMappingStep.Analyzing -> {
                // Show loading indicator
                Dialog(
                    onDismissRequest = { viewModel.cancelMapping() }
                ) {
                    Card {
                        Column(
                            modifier = Modifier.padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text("Analyzing payee names...")
                        }
                    }
                }
            }
            PayeeMappingStep.Reviewing -> {
                // Show payee mapping dialog
                PayeeMappingDialog(
                    unresolvedPayees = uiState.unresolvedPayees,
                    currentIndex = uiState.currentPayeeIndex,
                    allPayees = uiState.allPayees,
                    allCategories = uiState.allCategories,
                    allTags = uiState.allTags,
                    similarRecentlyCreated = uiState.similarRecentlyCreated,
                    recentlyCreatedPayees = uiState.recentlyCreatedPayees,
                    categorySuggestions = uiState.categorySuggestions,
                    onMapToExisting = { payeeId, categoryId, tagIds, remember ->
                        viewModel.mapToExistingPayee(payeeId, categoryId, tagIds, remember)
                    },
                    onCreateNew = { name, categoryId, tagIds, remember ->
                        viewModel.createNewPayee(name, categoryId, tagIds, remember)
                    },
                    onNext = { viewModel.nextPayee() },
                    onPrevious = { viewModel.previousPayee() },
                    onSkip = { viewModel.skipPayee() },
                    onSkipAll = { viewModel.skipAllPayees() },
                    onDismiss = { viewModel.cancelMapping() }
                )
            }
            PayeeMappingStep.Importing -> {
                // Show importing progress
                Dialog(
                    onDismissRequest = { }
                ) {
                    Card {
                        Column(
                            modifier = Modifier.padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text("Importing transactions...")
                        }
                    }
                }
            }
            PayeeMappingStep.None -> {
                // No dialog
            }
        }
    }
}

/** One brokerage row: "Buy 10 AAPL", its date, and its effect on the cash. */
@Composable
private fun InvestmentPreviewItem(row: ImportedInvestmentTransaction) {
    val shares = java.math.BigDecimal(row.shares).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    val title = when (row.action) {
        InvestmentAction.BUY -> "Buy $shares ${row.symbol}"
        InvestmentAction.SELL -> "Sell $shares ${row.symbol}"
        InvestmentAction.SELL_SHORT -> "Sell short $shares ${row.symbol}"
        InvestmentAction.BUY_TO_COVER -> "Buy to cover $shares ${row.symbol}"
        InvestmentAction.REINVEST -> "Reinvest $shares ${row.symbol}"
        InvestmentAction.INCOME -> listOfNotNull(
            when (row.incomeType?.uppercase()) {
                "DIV" -> "Dividend"
                "INTEREST" -> "Interest"
                "CGLONG", "CGSHORT" -> "Capital gain"
                else -> "Income"
            },
            row.symbol
        ).joinToString(" ")
        InvestmentAction.CASH -> row.memo ?: "Cash"
        InvestmentAction.SPLIT -> "Split ${row.symbol} ${formatSplitRatio(row.splitRatio ?: 1.0)}"
        InvestmentAction.RETURN_OF_CAPITAL -> "Return of capital ${row.symbol}"
        InvestmentAction.SHARES_IN -> "Shares in $shares ${row.symbol}"
        InvestmentAction.SHARES_OUT -> "Shares out $shares ${row.symbol}"
        InvestmentAction.JOURNAL -> row.memo ?: "Journal"
    }
    // The change to the account's cash: a reinvestment's income buys the shares, so it nets to zero.
    val cash = when (row.action) {
        InvestmentAction.BUY, InvestmentAction.BUY_TO_COVER -> -row.amount
        InvestmentAction.REINVEST, InvestmentAction.SHARES_IN, InvestmentAction.SHARES_OUT, InvestmentAction.JOURNAL -> 0L
        else -> row.amount
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                row.date.toString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            formatCurrency(if (row.action == InvestmentAction.REINVEST) row.amount else cash),
            style = MaterialTheme.typography.bodyMedium,
            color = if (cash >= 0) Color(0xFF4CAF50) else Color(0xFFF44336)
        )
    }
}

@Composable
private fun TransactionPreviewItem(txn: ImportedTransaction, categories: List<Category>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                txn.name,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                txn.date.toString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            formatCurrency(txn.amount),
            style = MaterialTheme.typography.bodyMedium,
            color = if (txn.amount >= 0) Color(0xFF4CAF50) else Color(0xFFF44336)
        )
    }
    // Split lines exactly as they'll be stored, indented under the transaction.
    importSplitPreviewLines(txn, categories).forEach { line ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                line.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                formatCurrency(line.amount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Spacer(Modifier.height(4.dp))
}

/** How many rows the CSV mapping card shows as they would import. */
private const val CSV_PREVIEW_ROWS = 5

private fun dateFormatLabel(format: DateFormat) = when (format) {
    DateFormat.MM_DD_YYYY -> "MM/DD/YYYY"
    DateFormat.DD_MM_YYYY -> "DD/MM/YYYY"
    DateFormat.YYYY_MM_DD -> "YYYY-MM-DD"
}

/**
 * The CSV column mapping: a dropdown per field listing the file's columns (name and an example value),
 * the date format, a "Flip signs" switch and the first rows as they would import. Inline in the
 * import screen (not a dialog), so the idle auto-lock sees the user's activity while they map.
 */
@Composable
private fun CsvMappingCard(
    csv: CsvMappingState,
    previewRows: List<ImportedTransaction>,
    onColumn: (CsvField, Int?) -> Unit,
    onSplitDebitCredit: (Boolean) -> Unit,
    onDateFormat: (DateFormat) -> Unit,
    onFlipSigns: (Boolean) -> Unit,
    onConfirm: () -> Unit
) {
    val mapping = csv.mapping
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("CSV columns", style = MaterialTheme.typography.titleSmall)
            Text(csv.message, style = MaterialTheme.typography.bodyMedium)
            if (!csv.confirmed) {
                Button(onClick = onConfirm) { Text("Use this layout") }
            }

            CsvColumnDropdown("Date", csv.file.columns, mapping.date, optional = false) { onColumn(CsvField.DATE, it) }
            CsvColumnDropdown("Description", csv.file.columns, mapping.description, optional = false) { onColumn(CsvField.DESCRIPTION, it) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.selectable(selected = !mapping.splitDebitCredit, onClick = { onSplitDebitCredit(false) }, role = Role.RadioButton)
                ) {
                    RadioButton(selected = !mapping.splitDebitCredit, onClick = null)
                    Text("One amount column")
                }
                Spacer(Modifier.width(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.selectable(selected = mapping.splitDebitCredit, onClick = { onSplitDebitCredit(true) }, role = Role.RadioButton)
                ) {
                    RadioButton(selected = mapping.splitDebitCredit, onClick = null)
                    Text("Separate debit and credit columns")
                }
            }
            if (mapping.splitDebitCredit) {
                CsvColumnDropdown("Debit (money out)", csv.file.columns, mapping.debit, optional = false) { onColumn(CsvField.DEBIT, it) }
                CsvColumnDropdown("Credit (money in)", csv.file.columns, mapping.credit, optional = false) { onColumn(CsvField.CREDIT, it) }
            } else {
                CsvColumnDropdown("Amount", csv.file.columns, mapping.amount, optional = false) { onColumn(CsvField.AMOUNT, it) }
            }
            CsvColumnDropdown("Memo (optional)", csv.file.columns, mapping.memo, optional = true) { onColumn(CsvField.MEMO, it) }

            CsvDateFormatDropdown(mapping.dateFormat, onDateFormat)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = mapping.flipSigns, onCheckedChange = onFlipSigns)
                Spacer(Modifier.width(8.dp))
                Text("Flip signs")
            }
            Text(
                "Purchases should show as negative.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val missing = mapping.missingFields
            if (missing.isNotEmpty()) {
                Text(
                    "Choose the column for: ${missing.joinToString(", ") { it.label }}.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            } else if (previewRows.isNotEmpty()) {
                Text("First rows as they will import:", style = MaterialTheme.typography.labelLarge)
                previewRows.forEach { txn ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${txn.date}  ${txn.name}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(
                            formatCurrency(txn.amount),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (txn.amount >= 0) Color(0xFF4CAF50) else Color(0xFFF44336)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CsvColumnDropdown(
    label: String,
    columns: List<CsvColumn>,
    selected: Int?,
    optional: Boolean,
    onSelect: (Int?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val none = if (optional) "None" else "Choose a column"
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected?.let { columns.getOrNull(it)?.label } ?: none,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (optional) {
                DropdownMenuItem(text = { Text("None") }, onClick = { onSelect(null); expanded = false })
            }
            columns.forEach { column ->
                DropdownMenuItem(text = { Text(column.label) }, onClick = { onSelect(column.index); expanded = false })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CsvDateFormatDropdown(format: DateFormat, onSelect: (DateFormat) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = dateFormatLabel(format),
            onValueChange = {},
            readOnly = true,
            label = { Text("Date format") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DateFormat.entries.forEach { option ->
                DropdownMenuItem(text = { Text(dateFormatLabel(option)) }, onClick = { onSelect(option); expanded = false })
            }
        }
    }
}

private fun formatMergeDate(date: kotlinx.datetime.LocalDate): String {
    val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    return "${months[date.month.ordinal]} ${date.day}, ${date.year}"
}
