package com.financeapp.ui.budget

import com.financeapp.ui.components.formatCentsToDecimal
import com.financeapp.ui.components.formatCurrency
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.financeapp.domain.model.AnnualBudgetProgress
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetWithSpending
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import com.financeapp.ui.components.parsePositiveCents
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetScreen(
    viewModel: BudgetViewModel,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    var deletingBudget by remember { mutableStateOf<BudgetWithSpending?>(null) }
    var deletingAnnual by remember { mutableStateOf<AnnualBudgetProgress?>(null) }
    var budgetToEdit by remember { mutableStateOf<BudgetWithSpending?>(null) }
    var annualToEdit by remember { mutableStateOf<AnnualBudgetProgress?>(null) }
    var availableCategories by remember { mutableStateOf<List<Pair<Long, String>>>(emptyList()) }

    LaunchedEffect(showAddDialog) {
        if (showAddDialog) {
            viewModel.getAvailableCategories { categories ->
                availableCategories = categories
            }
        }
    }

    val monthNames = MONTH_NAMES

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Budget") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { viewModel.copyLastMonthsBudgets() }) {
                        Text("Copy last month's budgets")
                    }
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Budget")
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
            // Month selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { viewModel.previousMonth() }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous")
                }
                Text(
                    "${monthNames[uiState.selectedMonth - 1]} ${uiState.selectedYear}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = { viewModel.nextMonth() }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next")
                }
            }

            // Summary card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Budgeted:")
                        Text(formatCurrency(uiState.summary.totalBudgeted))
                    }
                    if (uiState.summary.totalCarryover != 0L) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Carried over:")
                            Text(formatCurrency(uiState.summary.totalCarryover))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Spent:")
                        Text(
                            formatCurrency(uiState.summary.totalSpent),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    budgetUsedPercent(uiState.summary.totalSpent, uiState.summary.totalBudgeted + uiState.summary.totalCarryover)?.let { used ->
                        BudgetBar(usedPercent = used, monthElapsedPercent = uiState.monthElapsedPercent, label = "Whole budget")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("$used% of budget used", style = MaterialTheme.typography.bodySmall)
                            uiState.monthElapsedPercent?.let {
                                Text("$it% of the month gone", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Remaining:", fontWeight = FontWeight.Bold)
                        Text(
                            formatCurrency(uiState.summary.totalRemaining),
                            fontWeight = FontWeight.Bold,
                            color = if (uiState.summary.totalRemaining >= 0)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            uiState.message?.let { message ->
                MessageBanner(message = message, onDismiss = { viewModel.dismissMessage() })
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else if (uiState.summary.budgets.isEmpty() && uiState.annualBudgets.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "No budgets set",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Add budgets to track spending",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(onClick = { showAddDialog = true }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Add Budget")
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.summary.budgets) { budgetItem ->
                        BudgetCard(
                            item = budgetItem,
                            monthElapsedPercent = uiState.monthElapsedPercent,
                            onEdit = { budgetToEdit = budgetItem },
                            onDelete = { deletingBudget = budgetItem },
                            onRolloverChange = { viewModel.setRollover(budgetItem.budget.id, it) }
                        )
                    }
                    if (uiState.annualBudgets.isNotEmpty()) {
                        item {
                            AnnualBudgetsHeader(
                                year = uiState.selectedYear,
                                throughMonthName = monthNames[uiState.selectedMonth - 1],
                                count = uiState.annualBudgets.size,
                                budgeted = uiState.annualTotals.budgeted,
                                spent = uiState.annualTotals.spent,
                                paceToDate = uiState.annualPaceToDate
                            )
                        }
                        items(uiState.annualBudgets) { progress ->
                            AnnualBudgetCard(
                                progress = progress,
                                onEdit = { annualToEdit = progress },
                                onDelete = { deletingAnnual = progress }
                            )
                        }
                    }
                }
            }
        }
    }

    deletingBudget?.let { item ->
        com.financeapp.ui.components.ConfirmDeleteDialog(
            title = "Delete the ${item.categoryName} budget?",
            message = "Its amount for this month is removed. Your transactions are kept.",
            onConfirm = { viewModel.deleteBudget(item.budget.id); deletingBudget = null },
            onDismiss = { deletingBudget = null }
        )
    }

    deletingAnnual?.let { progress ->
        com.financeapp.ui.components.ConfirmDeleteDialog(
            title = "Delete the ${progress.item.categoryName} annual budget?",
            message = "Its amount for the whole year is removed. Your transactions are kept.",
            onConfirm = { viewModel.deleteAnnualBudget(progress.item.budget.id); deletingAnnual = null },
            onDismiss = { deletingAnnual = null }
        )
    }

    if (showAddDialog) {
        AddBudgetDialog(
            categories = availableCategories,
            existing = uiState.summary.budgets.associate { it.budget.categoryId to it.budget },
            onDismiss = { showAddDialog = false },
            onConfirm = { categoryId, amount, rollover, annual ->
                if (annual) viewModel.addAnnualBudget(categoryId, amount)
                else viewModel.addBudget(categoryId, amount, rollover)
                showAddDialog = false
            }
        )
    }

    budgetToEdit?.let { item ->
        EditBudgetDialog(
            categoryName = item.categoryName,
            label = "Monthly Budget",
            currentAmount = item.budget.amount,
            onDismiss = { budgetToEdit = null },
            onConfirm = { amount ->
                viewModel.updateBudget(item.budget.id, amount)
                budgetToEdit = null
            }
        )
    }

    annualToEdit?.let { progress ->
        EditBudgetDialog(
            categoryName = progress.item.categoryName,
            label = "Annual Budget",
            currentAmount = progress.item.budget.amount,
            onDismiss = { annualToEdit = null },
            onConfirm = { amount ->
                viewModel.addAnnualBudget(progress.item.budget.categoryId, amount)
                annualToEdit = null
            }
        )
    }
}

@Composable
private fun BudgetCard(
    item: BudgetWithSpending,
    monthElapsedPercent: Int?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRolloverChange: (Boolean) -> Unit
) {
    val progressColor = when {
        item.percentUsed >= 100 -> MaterialTheme.colorScheme.error
        item.percentUsed >= 80 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    item.categoryName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                EditBudgetButton("Edit ${item.categoryName} budget", onEdit)
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        Icons.Default.Delete,
                        "Delete",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            BudgetBar(
                usedPercent = item.percentUsed,
                monthElapsedPercent = monthElapsedPercent,
                label = item.categoryName,
                color = progressColor
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "${formatCurrency(item.spent)} of ${formatCurrency(item.available)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "${item.percentUsed}%",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = progressColor
                )
            }

            if (item.carryover != 0L) {
                Text(
                    "Carried over: ${formatCurrency(item.carryover)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.carryover < 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (item.remaining < 0) {
                Text(
                    "Over budget by ${formatCurrency(-item.remaining)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            RolloverToggle(checked = item.budget.rollover, onCheckedChange = onRolloverChange)
        }
    }
}

@Composable
private fun EditBudgetButton(description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(24.dp)) {
        Icon(Icons.Default.Edit, description, modifier = Modifier.size(18.dp))
    }
    Spacer(modifier = Modifier.width(8.dp))
}

/** Changes a budget's amount only; its rollover stays as it is. */
@Composable
private fun EditBudgetDialog(
    categoryName: String,
    label: String,
    currentAmount: Long,
    onDismiss: () -> Unit,
    onConfirm: (amount: Long) -> Unit
) {
    var amountText by remember { mutableStateOf(formatCentsToDecimal(currentAmount)) }
    val amount = parsePositiveCents(amountText)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Budget") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(categoryName)
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text(label) },
                    prefix = { Text("$") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { amount?.let(onConfirm) }, enabled = amount != null) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddBudgetDialog(
    categories: List<Pair<Long, String>>,
    /** The viewed month's budgets by category; adding one of these again replaces it. */
    existing: Map<Long, Budget>,
    onDismiss: () -> Unit,
    onConfirm: (categoryId: Long, amount: Long, rollover: Boolean, annual: Boolean) -> Unit
) {
    var chosenRollover by remember { mutableStateOf<Boolean?>(null) }
    var annual by remember { mutableStateOf(false) }
    var selectedCategoryId by remember { mutableStateOf(categories.firstOrNull()?.first ?: 0L) }
    var amountText by remember { mutableStateOf("") }
    var categoryExpanded by remember { mutableStateOf(false) }
    // Replacing a budget keeps its rollover unless the user changes it.
    val replaced = existing[selectedCategoryId]
    val rollover = chosenRollover ?: replaced?.rollover ?: false

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Budget") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // A monthly amount, or one amount for the whole year (TODO 4.6).
                Row(modifier = Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                    listOf(false to "Monthly", true to "Annual").forEach { (isAnnual, label) ->
                        Row(
                            modifier = Modifier
                                .selectable(selected = annual == isAnnual, role = Role.RadioButton, onClick = { annual = isAnnual })
                                .padding(end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = annual == isAnnual, onClick = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(label)
                        }
                    }
                }
                ExposedDropdownMenuBox(
                    expanded = categoryExpanded,
                    onExpandedChange = { categoryExpanded = it }
                ) {
                    OutlinedTextField(
                        value = categories.find { it.first == selectedCategoryId }?.second ?: "",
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
                        categories.forEach { (id, name) ->
                            DropdownMenuItem(
                                text = { Text(name) },
                                onClick = {
                                    selectedCategoryId = id
                                    categoryExpanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text(if (annual) "Annual Budget" else "Monthly Budget") },
                    prefix = { Text("$") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!annual) {
                    if (replaced != null) {
                        Text(
                            "Replaces this month's budget of ${formatCurrency(replaced.amount)}.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    RolloverToggle(checked = rollover, onCheckedChange = { chosenRollover = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val amount = parsePositiveCents(amountText) ?: return@Button
                    onConfirm(selectedCategoryId, amount, rollover && !annual, annual)
                },
                enabled = parsePositiveCents(amountText) != null && selectedCategoryId != 0L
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

/**
 * A budget's spent-so-far bar. While viewing the current month it also carries a thin marker at how
 * far through the month we are, so a bar past the marker is spending ahead of pace (TODO 2.8).
 */
@Composable
private fun BudgetBar(
    usedPercent: Int,
    monthElapsedPercent: Int?,
    label: String,
    paceLabel: String = "month pace",
    color: Color = when {
        usedPercent >= 100 -> MaterialTheme.colorScheme.error
        usedPercent >= 80 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
) {
    Box(modifier = Modifier.fillMaxWidth().height(12.dp), contentAlignment = Alignment.CenterStart) {
        LinearProgressIndicator(
            progress = { (usedPercent / 100f).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .semantics { contentDescription = "$label: $usedPercent% used" },
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
        if (monthElapsedPercent != null) {
            Box(
                modifier = Modifier.fillMaxWidth((monthElapsedPercent / 100f).coerceIn(0f, 1f)).fillMaxHeight(),
                contentAlignment = Alignment.CenterEnd
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.onSurface)
                        .semantics { contentDescription = "$label: $paceLabel" }
                )
            }
        }
    }
}

/**
 * "Roll over to next month": carry this budget's leftover (or overspend) into the same category's
 * budget next month, envelope style (TODO 4.1).
 */
@Composable
private fun RolloverToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text("Roll over to next month", style = MaterialTheme.typography.bodySmall)
    }
}

/** A note after copying budgets or a refused add (TODO 4.6), until the user dismisses it. */
@Composable
private fun MessageBanner(message: String, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss message")
            }
        }
    }
}

/** Heads the annual budgets: spending is counted from January 1 through the viewed month. */
@Composable
private fun AnnualBudgetsHeader(
    year: Int,
    throughMonthName: String,
    count: Int,
    budgeted: Long,
    spent: Long,
    paceToDate: Long
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("Annual budgets", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "$year, spent January through $throughMonthName",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (count > 1) {
            Text(
                "All annual budgets: ${formatCurrency(spent)} of ${formatCurrency(budgeted)}, even pace ${formatCurrency(paceToDate)}",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/**
 * An annual budget (TODO 4.6): spent this year against the annual amount, with a marker at where an
 * even pace through the year would be, the monthly pace (a twelfth) and how far ahead of pace it is.
 */
@Composable
private fun AnnualBudgetCard(progress: AnnualBudgetProgress, onEdit: () -> Unit, onDelete: () -> Unit) {
    val item = progress.item
    val amount = item.budget.amount
    val pacePercent = if (amount > 0) (progress.paceToDate * 100 / amount).toInt() else null
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(item.categoryName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                EditBudgetButton("Edit ${item.categoryName} annual budget", onEdit)
                IconButton(onClick = onDelete, modifier = Modifier.size(24.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        "Delete annual budget",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            BudgetBar(
                usedPercent = item.percentUsed,
                monthElapsedPercent = pacePercent,
                label = "${item.categoryName} (annual)",
                paceLabel = "year pace"
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${formatCurrency(item.spent)} of ${formatCurrency(amount)} this year",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("${item.percentUsed}%", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
            Text("Monthly pace: ${formatCurrency(item.monthlyPace)}", style = MaterialTheme.typography.bodySmall)
            Text(
                "Even pace by now: ${formatCurrency(progress.paceToDate)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (item.remaining < 0) {
                Text(
                    "Over budget by ${formatCurrency(-item.remaining)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (progress.aheadOfPaceBy > 0) {
                Text(
                    "Ahead of pace by ${formatCurrency(progress.aheadOfPaceBy)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }
}
