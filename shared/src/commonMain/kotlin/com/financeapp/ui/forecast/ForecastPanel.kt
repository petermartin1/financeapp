package com.financeapp.ui.forecast

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.ui.components.formatCurrency
import kotlinx.datetime.LocalDate

/** Cash-flow forecast: per-account projected balances over the chosen horizon (TODO 2.2). */
@Composable
fun ForecastPanel(viewModel: ForecastViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.uiState.collectAsState()

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Next", style = MaterialTheme.typography.bodyMedium)
            FORECAST_HORIZONS.forEach { days ->
                FilterChip(
                    selected = state.horizonDays == days,
                    onClick = { viewModel.setHorizon(days) },
                    label = { Text("${days} days") }
                )
            }
        }

        val forecast = state.forecast
        when {
            state.isLoading || forecast == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            forecast.accounts.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Nothing scheduled in the next ${state.horizonDays} days",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Add scheduled transactions or confirm subscriptions to see projected balances.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(forecast.accounts, key = { it.account.id }) { AccountForecastCard(it) }
            }
        }
    }
}

@Composable
private fun AccountForecastCard(forecast: AccountForecast) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(forecast.account.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text("Now ${formatCurrency(forecast.startingBalance)}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Projected ${formatCurrency(forecast.endingBalance)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                "Lowest ${formatCurrency(forecast.lowestBalance)} on ${formatForecastDate(forecast.lowestBalanceDate)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            forecast.firstNegativeDate?.let { date ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Text(
                        "Goes below zero on ${formatForecastDate(date)}",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            forecast.lines.forEach { line -> ForecastLineRow(line) }
        }
    }
}

@Composable
private fun ForecastLineRow(line: ForecastLine) {
    val event = line.event
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(formatForecastDate(event.date), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(96.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(event.description, style = MaterialTheme.typography.bodyMedium)
            val note = listOfNotNull(
                if (event.source == ForecastSource.SUBSCRIPTION) "Subscription" else null,
                if (event.isOverdue) "Overdue, not yet entered" else null
            ).joinToString(" · ")
            if (note.isNotEmpty()) {
                Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            formatCurrency(event.amount),
            color = if (event.amount >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        Text(
            formatCurrency(line.balanceAfter),
            fontWeight = FontWeight.Medium,
            color = if (line.balanceAfter < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.widthIn(min = 96.dp)
        )
    }
}

private val MONTH_ABBREVIATIONS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "Jan 14, 2027". */
internal fun formatForecastDate(date: LocalDate): String =
    "${MONTH_ABBREVIATIONS[date.monthNumber - 1]} ${date.dayOfMonth}, ${date.year}"
