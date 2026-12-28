package com.financeapp.ui.investments

import com.financeapp.domain.time.toCalendarDate
import com.financeapp.ui.components.formatCurrency
import java.util.Locale

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.DividendEvent
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingPerformance
import com.financeapp.domain.model.LotAnalytics
import com.financeapp.domain.model.PerformanceChartData
import com.financeapp.domain.model.TimeRange
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal const val HOLDING_CHART_TAG = "holdingChart"

/** Dividends listed before "Show all". */
private const val RECENT_DIVIDENDS = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HoldingDetailScreen(
    viewModel: HoldingDetailViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val holdingPerformance by viewModel.holdingPerformance.collectAsState()
    val selectedTimeRange by viewModel.selectedTimeRange.collectAsState()
    val chartData by viewModel.chartData.collectAsState()
    val dividends by viewModel.dividends.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val error by viewModel.error.collectAsState()
    val sales by viewModel.sales.collectAsState()
    val lots by viewModel.lots.collectAsState()
    val holding by viewModel.holding.collectAsState()
    val lotAnalytics by viewModel.lotAnalytics.collectAsState()
    val isManualPrice by viewModel.isManualPrice.collectAsState()
    var showLotsDialog by remember { mutableStateOf(false) }
    var showAllDividends by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = holdingPerformance?.symbol ?: holding?.symbol ?: "Loading...",
                            style = MaterialTheme.typography.titleLarge
                        )
                        (holdingPerformance?.name ?: holding?.name)?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // A manual price isn't refreshed; "Use quotes again" below switches back (TODO 0.44a).
                    if (!isManualPrice) IconButton(
                        onClick = { viewModel.refreshPrice() },
                        enabled = !isRefreshing
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                    }
                }
            )
        },
        modifier = modifier
    ) { paddingValues ->
        if (isLoading && holdingPerformance == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (isManualPrice) {
                    item { ManualPriceCard(onUseQuotesAgain = { viewModel.useQuotesAgain() }) }
                }

                // Performance Summary Card
                item {
                    holdingPerformance?.let { performance ->
                        PerformanceSummaryCard(performance)
                    }
                }

                item {
                    LotsSummaryCard(
                        lots = lots,
                        analytics = lotAnalytics,
                        onManageLots = { showLotsDialog = true }
                    )
                }

                // Performance Chart with Time Range Selector
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(
                                text = "Performance",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            // Time Range Selector
                            TimeRangeSelector(
                                selectedRange = selectedTimeRange,
                                onRangeSelected = { viewModel.selectTimeRange(it) }
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            // Chart
                            chartData?.let { data ->
                                if (data.dataPoints.isNotEmpty()) {
                                    PerformanceValueChart(data, Modifier.fillMaxWidth().testTag(HOLDING_CHART_TAG))
                                } else {
                                    Text(
                                        text = "No data available for this time range",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 32.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Dividends Section
                if (dividends.isNotEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Dividends",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )

                                    val totalDividends = dividends.sumOf { it.amount }
                                    Text(
                                        text = formatCurrency(totalDividends),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                val shown = if (showAllDividends) dividends else dividends.take(RECENT_DIVIDENDS)
                                shown.forEach { dividend ->
                                    DividendItem(dividend)
                                    if (dividend != shown.last()) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                    }
                                }
                                if (dividends.size > RECENT_DIVIDENDS) {
                                    TextButton(onClick = { showAllDividends = !showAllDividends }) {
                                        Text(if (showAllDividends) "Show fewer" else "Show all ${dividends.size}")
                                    }
                                }
                            }
                        }
                    }
                }

                // Error message
                error?.let { errorMessage ->
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { viewModel.clearError() }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Dismiss",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val currentPerformance = holdingPerformance
    if (showLotsDialog && currentPerformance != null) {
        val dialogHolding = Holding(
            id = viewModel.holdingId,
            accountId = 0,
            symbol = currentPerformance.symbol,
            name = currentPerformance.name,
            shares = currentPerformance.quantity,
            costBasis = currentPerformance.costBasis
        )
        ManageLotsDialog(
            holding = dialogHolding,
            analytics = lotAnalytics,
            onDismiss = { showLotsDialog = false },
            onAddLot = { date, purpose, shares, costBasis, notes, paidFromCash ->
                viewModel.addLot(date, purpose, shares, costBasis, notes, paidFromCash)
            },
            onUpdateLot = { lot, date, purpose, shares, costBasis, notes ->
                viewModel.updateLot(lot, date, purpose, shares, costBasis, notes)
            },
            onDeleteLot = { lotId ->
                viewModel.deleteLot(lotId)
            },
            sales = sales,
            onSell = { sale ->
                viewModel.sellShares(sale.date, sale.shares, sale.proceeds, sale.lotId, sale.depositToCash)
            },
            onUndoSale = { saleId -> viewModel.undoSale(saleId) },
            onSetLotCovered = { lotId, covered -> viewModel.setLotCovered(lotId, covered) }
        )
    }
}

@Composable
private fun PerformanceSummaryCard(performance: HoldingPerformance) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            // Current Value
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Current Value",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatCurrency(performance.currentValue),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatCurrency(performance.gainLoss),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (performance.gainLoss >= 0)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${if (performance.gainLossPercent >= 0) "+" else ""}${String.format(Locale.ROOT, "%.2f", performance.gainLossPercent)}%",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (performance.gainLoss >= 0)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            // Details Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                MetricItem("Shares", formatHoldingShares(performance.quantity), Modifier.weight(1f))
                MetricItem("Cost Basis", formatCurrency(performance.costBasis), Modifier.weight(1f))
                MetricItem("Price", formatCurrency(performance.currentPrice), Modifier.weight(1f))
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Day Change
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Today's Change",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = formatCurrency(performance.dayChange),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (performance.dayChange >= 0)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "(${if (performance.dayChangePercent >= 0) "+" else ""}${String.format(Locale.ROOT, "%.2f", performance.dayChangePercent)}%)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (performance.dayChange >= 0)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun TimeRangeSelector(
    selectedRange: TimeRange,
    onRangeSelected: (TimeRange) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TimeRange.entries.forEach { range ->
            FilterChip(
                selected = selectedRange == range,
                onClick = { onRangeSelected(range) },
                label = { Text(range.label) }
            )
        }
    }
}

@Composable
private fun DividendItem(dividend: DividendEvent) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = formatDate(dividend.paymentDate),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = formatCurrency(dividend.perShare) + " per share",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatCurrency(dividend.amount),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            if (dividend.isReinvested) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = "Reinvested",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun LotsSummaryCard(
    lots: List<HoldingLot>,
    analytics: List<LotAnalytics>,
    onManageLots: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Lots",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${lots.size} tracked",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onManageLots) {
                    Text("Manage")
                }
            }

            val totalShares = lots.sumOf { it.shares }
            val totalCostBasis = analytics.sumOf { it.adjustedCostBasis }
            val totalMarketValue = analytics.sumOf { it.marketValue ?: 0L }
            val totalGain = analytics.sumOf { it.gainLoss ?: 0L }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Total Shares", style = MaterialTheme.typography.labelSmall)
                        Text(
                            formatHoldingShares(totalShares),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Cost Basis", style = MaterialTheme.typography.labelSmall)
                        Text(
                            formatHoldingCurrency(totalCostBasis),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                if (analytics.any { it.marketValue != null }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Market Value", style = MaterialTheme.typography.labelSmall)
                            Text(
                                formatHoldingCurrency(totalMarketValue),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Unrealized Gain", style = MaterialTheme.typography.labelSmall)
                            val color = if (totalGain >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            Text(
                                formatHoldingCurrency(totalGain),
                                style = MaterialTheme.typography.bodyMedium,
                                color = color,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Price data unavailable for current lots.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (lots.isEmpty()) {
                Text(
                    text = "No lots recorded. Track purchase lots to improve performance reporting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    analytics.take(3).forEach { analytic ->
                        LotRow(
                            analytics = analytic,
                            onEdit = onManageLots,
                            onDelete = onManageLots
                        )
                    }
                    if (analytics.size > 3) {
                        Text(
                            text = "+${analytics.size - 3} more lots",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}


/** A dividend's payment date: a calendar date stored as UTC midnight (TODO 0.10). */
private fun formatDate(timestamp: Long): String {
    val date = timestamp.toCalendarDate()
    return "${date.month.name.take(3)} ${date.dayOfMonth}, ${date.year}"
}

/** Says the price was typed in by hand and offers to go back to quotes (TODO 0.44a). */
@Composable
private fun ManualPriceCard(onUseQuotesAgain: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                ManualPriceLabel()
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "You entered this price by hand. Price refreshes leave it alone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onUseQuotesAgain) { Text("Use quotes again") }
        }
    }
}
