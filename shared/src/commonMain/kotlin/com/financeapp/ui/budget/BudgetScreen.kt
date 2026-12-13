package com.financeapp.ui.budget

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
import com.financeapp.domain.model.BudgetWithSpending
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
    var availableCategories by remember { mutableStateOf<List<Pair<Long, String>>>(emptyList()) }

    LaunchedEffect(showAddDialog) {
        if (showAddDialog) {
            viewModel.getAvailableCategories { categories ->
                availableCategories = categories
            }
        }
    }

    val monthNames = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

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

            Spacer(modifier = Modifier.height(16.dp))

            if (uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else if (uiState.summary.budgets.isEmpty()) {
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
                            onDelete = { viewModel.deleteBudget(budgetItem.budget.id) },
                            onRolloverChange = { viewModel.setRollover(budgetItem.budget.id, it) }
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddBudgetDialog(
            categories = availableCategories,
            onDismiss = { showAddDialog = false },
            onConfirm = { categoryId, amount, rollover ->
                viewModel.addBudget(categoryId, amount, rollover)
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun BudgetCard(
    item: BudgetWithSpending,
    monthElapsedPercent: Int?,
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
                    style = MaterialTheme.typography.titleMedium
                )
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddBudgetDialog(
    categories: List<Pair<Long, String>>,
    onDismiss: () -> Unit,
    onConfirm: (categoryId: Long, amount: Long, rollover: Boolean) -> Unit
) {
    var rollover by remember { mutableStateOf(false) }
    var selectedCategoryId by remember { mutableStateOf(categories.firstOrNull()?.first ?: 0L) }
    var amountText by remember { mutableStateOf("") }
    var categoryExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Budget") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
                    label = { Text("Monthly Budget") },
                    prefix = { Text("$") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                RolloverToggle(checked = rollover, onCheckedChange = { rollover = it })
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val amount = parsePositiveCents(amountText) ?: return@Button
                    onConfirm(selectedCategoryId, amount, rollover)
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
                        .semantics { contentDescription = "$label: month pace" }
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
