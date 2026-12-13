package com.financeapp.ui.alerts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.forecast.formatForecastDate

/**
 * The dashboard's alert list (TODO 4.2). Shows nothing when there is nothing to report, so a
 * healthy ledger doesn't get an empty card. A low-balance alert opens its account.
 */
@Composable
fun AlertsPanel(
    viewModel: AlertsViewModel,
    onAccountClick: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    if (state.isLoading || state.alerts.isEmpty()) return
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Alerts (${state.alerts.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            state.alerts.forEach { alert ->
                val click = (alert as? Alert.LowBalance)?.let { low -> { onAccountClick(low.accountId) } }
                Row(
                    modifier = Modifier.fillMaxWidth().let { if (click != null) it.clickable(onClick = click) else it },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(alertIcon(alert), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text(
                        alertText(alert),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.snooze(alert) }) { Text("Snooze 7d") }
                    TextButton(onClick = { viewModel.dismiss(alert) }) { Text("Dismiss") }
                }
            }
        }
    }
}

private fun alertIcon(alert: Alert): ImageVector = when (alert) {
    is Alert.BillDue -> if (alert.isOverdue) Icons.Default.Warning else Icons.Default.Event
    is Alert.LowBalance, is Alert.BudgetOverspent -> Icons.Default.Warning
    is Alert.SubscriptionPriceIncrease -> Icons.AutoMirrored.Filled.TrendingUp
}

/** The one-line wording of an alert. */
internal fun alertText(alert: Alert): String = when (alert) {
    is Alert.BillDue -> if (alert.isOverdue) {
        "${alert.description} (${formatCurrency(-alert.amount)}) was due ${formatForecastDate(alert.dueDate)} and hasn't been entered"
    } else {
        "${alert.description} (${formatCurrency(-alert.amount)}) is due ${formatForecastDate(alert.dueDate)} from ${alert.accountName}"
    }
    is Alert.LowBalance -> "${alert.accountName} balance is low: ${formatCurrency(alert.balance)}"
    is Alert.BudgetOverspent -> if (alert.annualYear != null)
        "${alert.categoryName} is over its ${alert.annualYear} annual budget: ${formatCurrency(alert.spent)} spent of ${formatCurrency(alert.available)}"
    else
        "${alert.categoryName} is over budget: ${formatCurrency(alert.spent)} spent of ${formatCurrency(alert.available)}"
    is Alert.SubscriptionPriceIncrease ->
        "${alert.name} went up from ${formatCurrency(alert.previousAmount)} to ${formatCurrency(alert.newAmount)} on ${formatForecastDate(alert.chargedOn)}"
}
