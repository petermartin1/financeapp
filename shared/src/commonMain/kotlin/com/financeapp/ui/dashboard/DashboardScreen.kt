package com.financeapp.ui.dashboard

import com.financeapp.ui.components.formatCurrency
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.DashboardWidgetType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.ui.animations.AnimatedCurrencyLarge
import com.financeapp.ui.animations.AnimatedCurrency
import com.financeapp.ui.animations.StaggeredListItem
import com.financeapp.ui.animations.pressAnimation
import com.financeapp.ui.alerts.AlertsPanel
import com.financeapp.ui.alerts.AlertsViewModel
import com.financeapp.ui.transactions.transactionDisplayTitle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.domain.model.NetWorthPoint
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onAccountClick: (Long) -> Unit,
    onCustomize: () -> Unit,
    modifier: Modifier = Modifier,
    /** Bills due, overspent budgets, low balances and price increases (TODO 4.2); null hides the panel. */
    alertsViewModel: AlertsViewModel? = null
) {
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.loadDashboard()
    }

    if (uiState.isLoading) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator()
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val enabledWidgets = uiState.dashboardConfig.widgets
                .filter { it.enabled }
                .sortedBy { it.order }

            item(key = "customize") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onCustomize) {
                        Icon(Icons.Default.Tune, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Customize")
                    }
                }
            }

            if (alertsViewModel != null) {
                item(key = "alerts") {
                    AlertsPanel(viewModel = alertsViewModel, onAccountClick = onAccountClick)
                }
            }

            items(enabledWidgets) { widget ->
                when (widget.type) {
                    DashboardWidgetType.NET_WORTH -> {
                        NetWorthWidget(totalBalance = uiState.totalBalance, history = uiState.netWorthHistory)
                    }
                    DashboardWidgetType.ACCOUNTS_SUMMARY -> {
                        AccountsSummaryWidget(
                            accounts = uiState.accounts,
                            onAccountClick = onAccountClick
                        )
                    }
                    DashboardWidgetType.RECENT_TRANSACTIONS -> {
                        RecentTransactionsWidget(
                            transactions = uiState.recentTransactions
                        )
                    }
                    DashboardWidgetType.BUDGET_PROGRESS -> {
                        BudgetProgressWidget(
                            spent = uiState.monthlyBudgetSpent,
                            total = uiState.monthlyBudgetTotal,
                            hasMonthly = uiState.hasMonthlyBudgets,
                            annualSpent = uiState.annualBudgetSpent,
                            annualTotal = uiState.annualBudgetTotal,
                            annualPaceToDate = uiState.annualBudgetPaceToDate
                        )
                    }
                    DashboardWidgetType.SPENDING_BY_CATEGORY -> {
                        SpendingByCategoryWidget(
                            spending = uiState.spendingByCategory
                        )
                    }
                    DashboardWidgetType.GOALS -> GoalsWidget(goals = uiState.goals)
                    DashboardWidgetType.SUBSCRIPTIONS -> SubscriptionsWidget(
                        subscriptions = uiState.subscriptions,
                        monthlyCents = uiState.subscriptionsMonthlyCents
                    )
                }
            }
        }
    }
}

@Composable
private fun NetWorthWidget(totalBalance: Long, history: List<NetWorthPoint>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = "Net Worth",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            AnimatedCurrencyLarge(
                amountCents = totalBalance,
                modifier = Modifier,
                showSign = false
            )
            // A trend needs at least one past month-end next to today (TODO 2.8).
            if (history.size >= 2) {
                Spacer(Modifier.height(8.dp))
                NetWorthSparkline(
                    values = history.map { it.netWorth },
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.fillMaxWidth().height(40.dp)
                )
            }
        }
    }
}

/** Month-end net worth, oldest first, as a bare line scaled between its own low and high. */
@Composable
private fun NetWorthSparkline(values: List<Long>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.semantics { contentDescription = "Net worth trend" }) {
        val low = values.min()
        val span = (values.max() - low).toFloat()
        val stepX = size.width / (values.size - 1)
        val inset = 2.dp.toPx()
        val usable = size.height - 2 * inset
        val path = Path()
        values.forEachIndexed { i, v ->
            // A flat history sits mid-height rather than dividing by zero.
            val fraction = if (span == 0f) 0.5f else (v - low) / span
            val x = i * stepX
            val y = inset + usable * (1f - fraction)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun AccountsSummaryWidget(
    accounts: List<AccountWithBalance>,
    onAccountClick: (Long) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Accounts",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            accounts.take(5).forEachIndexed { index, account ->
                StaggeredListItem(
                    index = index,
                    staggerDelayMillis = 30,
                    itemDurationMillis = 250
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAccountClick(account.account.id) }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = account.account.name,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        AnimatedCurrency(
                            amountCents = account.balance,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = if (account.balance >= 0)
                                MaterialTheme.colorScheme.onSurface
                            else
                                MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
            if (accounts.size > 5) {
                Text(
                    text = "+${accounts.size - 5} more",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RecentTransactionsWidget(transactions: List<TransactionWithDetails>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Recent Transactions",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (transactions.isEmpty()) {
                Text(
                    text = "No recent transactions",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                transactions.forEachIndexed { index, txn ->
                    StaggeredListItem(
                        index = index,
                        staggerDelayMillis = 30,
                        itemDurationMillis = 250
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = transactionDisplayTitle(
                                        txn.payeeName, txn.transaction.importedName, txn.transaction.memo
                                    ),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = if (txn.isSplit) "Split" else txn.categoryName ?: "Uncategorized",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            AnimatedCurrency(
                                amountCents = txn.transaction.amount,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (txn.transaction.amount >= 0)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BudgetProgressWidget(
    spent: Long,
    total: Long,
    hasMonthly: Boolean,
    annualSpent: Long = 0,
    annualTotal: Long = 0,
    annualPaceToDate: Long = 0
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Monthly Budget",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (total > 0) {
                val progress = (spent.toFloat() / total).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (progress > 0.9f) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${formatCurrency(spent)} of ${formatCurrency(total)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (hasMonthly) {
                // Overspending carried over from last month can leave nothing, or less, for this one.
                val over = spent > total
                LinearProgressIndicator(
                    progress = { if (over) 1f else 0f },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (over) "Overspent by ${formatCurrency(spent - total)}"
                    else "${formatCurrency(spent)} of ${formatCurrency(total)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // This year's annual budgets, spent so far against an even pace (TODO 4.6).
            if (annualTotal > 0) {
                if (hasMonthly) Spacer(modifier = Modifier.height(12.dp))
                val annualProgress = (annualSpent.toFloat() / annualTotal).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { annualProgress },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (annualSpent > annualTotal) MaterialTheme.colorScheme.error
                    else if (annualSpent > annualPaceToDate) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Annual budgets: ${formatCurrency(annualSpent)} of ${formatCurrency(annualTotal)} this year",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Even pace by today: ${formatCurrency(annualPaceToDate)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!hasMonthly && annualTotal <= 0) {
                Text(
                    text = "No budget set",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SpendingByCategoryWidget(spending: Map<String, Long>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Spending This Month",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (spending.isEmpty()) {
                Text(
                    text = "No spending this month",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val top = spending.entries.sortedByDescending { it.value }.take(5)
                // Each row carries a bar scaled to the biggest category: a mini bar chart (TODO 2.8).
                val largest = top.first().value.coerceAtLeast(1)
                top.forEach { (category, amount) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = category,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = formatCurrency(amount),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (amount.toFloat() / largest).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp)
                                .semantics { contentDescription = "$category share of spending" },
                            color = MaterialTheme.colorScheme.error,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            drawStopIndicator = {}
                        )
                    }
            }
        }
    }
}

/** Savings goals at a glance: the first few with progress bars (TODO 2.8). */
@Composable
private fun GoalsWidget(goals: List<GoalWithProgress>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Savings Goals",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (goals.isEmpty()) {
                Text(
                    text = "No savings goals yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                goals.take(MAX_TILE_ROWS).forEach { item ->
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = item.goal.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (item.progress.isComplete) "Done" else "${item.progress.percent}%",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        LinearProgressIndicator(
                            progress = { item.progress.percent / 100f },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                .semantics { contentDescription = "${item.goal.name} progress" }
                        )
                        Text(
                            text = "${formatCurrency(item.progress.currentCents)} of ${formatCurrency(item.goal.targetAmountCents)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (goals.size > MAX_TILE_ROWS) {
                    Text(
                        text = "+${goals.size - MAX_TILE_ROWS} more",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Recurring charges: the monthly total and the next few due (TODO 2.8). */
@Composable
private fun SubscriptionsWidget(subscriptions: List<DetectedSubscription>, monthlyCents: Long) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Subscriptions",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (subscriptions.isEmpty()) {
                Text(
                    text = "No subscriptions found",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "About ${formatCurrency(monthlyCents)} a month · ${subscriptions.size} active",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                subscriptions.take(MAX_TILE_ROWS).forEach { sub ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = sub.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "next ${sub.nextExpectedDate}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(text = formatCurrency(sub.medianAmountCents), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (subscriptions.size > MAX_TILE_ROWS) {
                    Text(
                        text = "+${subscriptions.size - MAX_TILE_ROWS} more",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private const val MAX_TILE_ROWS = 3

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardCustomizeDialog(
    viewModel: DashboardViewModel,
    onDismiss: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Customize Dashboard") },
        text = {
            Column {
                uiState.dashboardConfig.widgets.forEach { widget ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = widget.enabled,
                            onCheckedChange = { viewModel.toggleWidget(widget.id, it) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when (widget.type) {
                                DashboardWidgetType.NET_WORTH -> "Net Worth"
                                DashboardWidgetType.ACCOUNTS_SUMMARY -> "Accounts Summary"
                                DashboardWidgetType.RECENT_TRANSACTIONS -> "Recent Transactions"
                                DashboardWidgetType.BUDGET_PROGRESS -> "Budget Progress"
                                DashboardWidgetType.SPENDING_BY_CATEGORY -> "Spending by Category"
                                DashboardWidgetType.GOALS -> "Savings Goals"
                                DashboardWidgetType.SUBSCRIPTIONS -> "Subscriptions"
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                viewModel.resetToDefaults()
            }) {
                Text("Reset")
            }
        }
    )
}

