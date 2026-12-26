package com.financeapp.ui.scheduled

import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.forecast.ForecastPanel
import com.financeapp.ui.forecast.ForecastViewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.TransactionFrequency
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import com.financeapp.ui.components.parsePositiveCents
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledScreen(
    viewModel: ScheduledViewModel,
    accounts: List<Account>,
    categories: List<Category>,
    onBack: () -> Unit,
    /** When given, a "Forecast" tab shows projected balances (TODO 2.2). */
    forecastViewModel: ForecastViewModel? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    var showForecast by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ScheduledTransactionWithDetails?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Scheduled Transactions") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.enterDueTransactions() }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Enter Due")
                    }
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (forecastViewModel != null) {
                TabRow(selectedTabIndex = if (showForecast) 1 else 0) {
                    Tab(selected = !showForecast, onClick = { showForecast = false }, text = { Text("Schedule") })
                    Tab(selected = showForecast, onClick = { showForecast = true }, text = { Text("Forecast") })
                }
                if (showForecast) {
                    ForecastPanel(forecastViewModel)
                    return@Column
                }
            }

            // Entered notification
            uiState.lastEnteredCount?.let { count ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.CheckCircle, null)
                        Text("$count transaction(s) entered", modifier = Modifier.weight(1f))
                        IconButton(onClick = { viewModel.clearEnteredCount() }) {
                            Icon(Icons.Default.Close, "Dismiss")
                        }
                    }
                }
            }

            if (uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else if (uiState.scheduledTransactions.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "No scheduled transactions",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Add recurring bills or income",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(onClick = { showAddDialog = true }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Add Scheduled Transaction")
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.scheduledTransactions) { item ->
                        ScheduledTransactionCard(
                            item = item,
                            onSkip = { viewModel.skipNextOccurrence(item.scheduled.id) },
                            onDelete = { deleting = item }
                        )
                    }
                }
            }
        }
    }

    deleting?.let { item ->
        com.financeapp.ui.components.ConfirmDeleteDialog(
            title = "Delete this schedule?",
            message = "Nothing more is entered from it. Transactions it already entered are kept.",
            onConfirm = { viewModel.deleteScheduledTransaction(item.scheduled.id); deleting = null },
            onDismiss = { deleting = null }
        )
    }

    if (showAddDialog) {
        AddScheduledDialog(
            accounts = accounts,
            categories = categories,
            onDismiss = { showAddDialog = false },
            payees = uiState.payees,
            onConfirm = { accountId, payeeName, categoryId, amount, memo, frequency, startDate, endDate ->
                viewModel.addScheduledTransaction(
                    accountId = accountId, payeeId = null, categoryId = categoryId, amount = amount, memo = memo,
                    frequency = frequency, nextDate = startDate, endDate = endDate, payeeName = payeeName
                )
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun ScheduledTransactionCard(
    item: ScheduledTransactionWithDetails,
    onSkip: () -> Unit,
    onDelete: () -> Unit
) {
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    val isDue = item.scheduled.nextDate <= today

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = if (isDue) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        } else {
            CardDefaults.cardColors()
        }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        item.loanAccountName?.let { "Loan payment to $it" } ?: item.payeeName ?: "No Payee",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        item.accountName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (item.loanAccountName != null) {
                        // TODO 2.9: entering it records a split loan payment, not this flat amount.
                        Text(
                            "Splits into principal and interest (plus any escrow) when entered",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    formatCurrency(item.scheduled.amount),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (item.scheduled.amount >= 0)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Next: ${item.scheduled.nextDate}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        item.scheduled.frequency.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row {
                    IconButton(onClick = onSkip) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            "Skip",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Default.Delete,
                            "Delete",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddScheduledDialog(
    accounts: List<Account>,
    categories: List<Category>,
    payees: List<Payee>,
    onDismiss: () -> Unit,
    /** accountId, payee name, categoryId, signed amount, memo, frequency, start date, end date */
    onConfirm: (Long, String?, Long?, Long, String?, TransactionFrequency, LocalDate, LocalDate?) -> Unit
) {
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull()?.id ?: 0L) }
    var selectedCategoryId by remember { mutableStateOf<Long?>(null) }
    var payeeText by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var memo by remember { mutableStateOf("") }
    var selectedFrequency by remember { mutableStateOf(TransactionFrequency.MONTHLY) }
    var isExpense by remember { mutableStateOf(true) }

    val today = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }
    var startText by remember { mutableStateOf(today.toString()) }
    var hasEndDate by remember { mutableStateOf(false) }
    var endText by remember { mutableStateOf("") }
    val startDate = parseIsoDate(startText)
    val endDate = if (hasEndDate) parseIsoDate(endText) else null
    val datesValid = startDate != null &&
        (!hasEndDate || (endDate != null && endDate >= startDate))

    // Only categories of the matching kind, so an expense can't be filed under an income category.
    val availableCategories = categories.filter {
        it.type == if (isExpense) CategoryType.EXPENSE else CategoryType.INCOME
    }
    val payeeSuggestions = remember(payeeText, payees) {
        if (payeeText.isBlank()) emptyList()
        else payees.filter {
            it.name.contains(payeeText.trim(), ignoreCase = true) && !it.name.equals(payeeText.trim(), ignoreCase = true)
        }.take(5)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Scheduled Transaction") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                // Account dropdown
                var accountExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = accountExpanded,
                    onExpandedChange = { accountExpanded = it }
                ) {
                    OutlinedTextField(
                        value = accounts.find { it.id == selectedAccountId }?.name ?: "",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Account") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = accountExpanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = accountExpanded,
                        onDismissRequest = { accountExpanded = false }
                    ) {
                        accounts.forEach { account ->
                            DropdownMenuItem(
                                text = { Text(account.name) },
                                onClick = {
                                    selectedAccountId = account.id
                                    accountExpanded = false
                                }
                            )
                        }
                    }
                }

                // Amount
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("Amount") },
                        prefix = { Text("$") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    FilterChip(
                        selected = isExpense,
                        onClick = {
                            isExpense = !isExpense
                            selectedCategoryId = null // the chosen category was of the other kind
                        },
                        label = { Text(if (isExpense) "Expense" else "Income") }
                    )
                }

                // Payee (free text; matched to an existing payee ignoring case and spaces, else created)
                Column {
                    OutlinedTextField(
                        value = payeeText,
                        onValueChange = { payeeText = it },
                        label = { Text("Payee") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (payeeSuggestions.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            payeeSuggestions.forEach { p ->
                                SuggestionChip(onClick = { payeeText = p.name }, label = { Text(p.name) })
                            }
                        }
                    }
                }

                // Category dropdown
                var categoryExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = categoryExpanded,
                    onExpandedChange = { categoryExpanded = it }
                ) {
                    OutlinedTextField(
                        value = availableCategories.find { it.id == selectedCategoryId }?.name ?: "None",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Category") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = categoryExpanded,
                        onDismissRequest = { categoryExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("None") },
                            onClick = {
                                selectedCategoryId = null
                                categoryExpanded = false
                            }
                        )
                        availableCategories.forEach { category ->
                            DropdownMenuItem(
                                text = { Text(category.name) },
                                onClick = {
                                    selectedCategoryId = category.id
                                    categoryExpanded = false
                                }
                            )
                        }
                    }
                }

                // Frequency dropdown
                var freqExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = freqExpanded,
                    onExpandedChange = { freqExpanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedFrequency.displayName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Frequency") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = freqExpanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = freqExpanded,
                        onDismissRequest = { freqExpanded = false }
                    ) {
                        TransactionFrequency.entries.forEach { freq ->
                            DropdownMenuItem(
                                text = { Text(freq.displayName) },
                                onClick = {
                                    selectedFrequency = freq
                                    freqExpanded = false
                                }
                            )
                        }
                    }
                }

                // Start and optional end date
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    label = { Text("Start date (YYYY-MM-DD)") },
                    isError = startDate == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = hasEndDate,
                        onCheckedChange = {
                            hasEndDate = it
                            if (it && endText.isBlank()) endText = startText
                        }
                    )
                    Text(
                        "Ends on a date",
                        modifier = Modifier.clickable {
                            hasEndDate = !hasEndDate
                            if (hasEndDate && endText.isBlank()) endText = startText
                        }
                    )
                }
                if (hasEndDate) {
                    OutlinedTextField(
                        value = endText,
                        onValueChange = { endText = it },
                        label = { Text("End date (YYYY-MM-DD)") },
                        isError = endDate == null || (startDate != null && endDate < startDate),
                        supportingText = if (endDate != null && startDate != null && endDate < startDate) {
                            { Text("End date is before the start date") }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Memo
                OutlinedTextField(
                    value = memo,
                    onValueChange = { memo = it },
                    label = { Text("Memo (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val amount = parsePositiveCents(amountText) ?: return@Button
                    val start = startDate ?: return@Button
                    if (!datesValid) return@Button
                    val signedAmount = if (isExpense) -amount else amount
                    onConfirm(
                        selectedAccountId,
                        payeeText.trim().ifEmpty { null },
                        selectedCategoryId?.takeIf { id -> availableCategories.any { it.id == id } },
                        signedAmount,
                        memo.takeIf { it.isNotBlank() },
                        selectedFrequency,
                        start,
                        endDate
                    )
                },
                enabled = parsePositiveCents(amountText) != null && selectedAccountId != 0L && datesValid
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}


/** Parses a strict YYYY-MM-DD date, or null when it is malformed or not a real date. */
private fun parseIsoDate(text: String): LocalDate? =
    runCatching { LocalDate.parse(text.trim()) }.getOrNull()
