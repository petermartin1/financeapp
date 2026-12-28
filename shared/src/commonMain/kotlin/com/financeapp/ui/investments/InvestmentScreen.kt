package com.financeapp.ui.investments

import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.components.formatCentsToDecimal
import java.util.Locale

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.AssetAllocation
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import com.financeapp.domain.investments.AssetClass
import com.financeapp.domain.investments.AssetClassRow
import com.financeapp.domain.investments.RebalancePlan
import com.financeapp.domain.investments.TargetMode
import com.financeapp.domain.investments.RebalanceRow
import com.financeapp.domain.investments.Rebalancing
import com.financeapp.ui.components.AmountField
import com.financeapp.ui.components.PercentageField
import com.financeapp.ui.components.parseDecimalToCents
import androidx.compose.ui.platform.testTag
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.LotAnalytics
import com.financeapp.domain.model.ShortPosition
import com.financeapp.ui.components.forms.DatePickerField
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import com.financeapp.ui.components.parseNonNegativeCents
import com.financeapp.ui.components.parsePositiveCents
import com.financeapp.ui.components.parsePositiveShares
import kotlin.math.abs
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestmentScreen(
    viewModel: InvestmentViewModel,
    performanceViewModel: PerformanceTabViewModel,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    var selectedHolding by remember { mutableStateOf<HoldingWithPrice?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var confirmDeleteHolding by remember { mutableStateOf(false) }
    var showPriceDialog by remember { mutableStateOf(false) }
    var showLotsDialog by remember { mutableStateOf(false) }
    var pricingShort by remember { mutableStateOf<ShortPosition?>(null) }
    var showShortTrades by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Investments") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.refreshAllPrices() },
                        enabled = !isRefreshing
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh Prices")
                        }
                    }
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Holding")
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
            // Portfolio Summary Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = "Portfolio Value",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = formatCurrency(uiState.portfolio.totalMarketValue),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "Cost Basis",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = formatCurrency(uiState.portfolio.totalCostBasis),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "Total Gain/Loss",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${formatCurrency(uiState.portfolio.totalGainLoss)} (${String.format(Locale.ROOT, "%.2f", uiState.portfolio.totalGainLossPercent)}%)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (uiState.portfolio.totalGainLoss >= 0)
                                    Color(0xFF4CAF50) else Color(0xFFF44336)
                            )
                        }
                    }
                    if (uiState.portfolio.shorts.isNotEmpty()) {
                        Text(
                            "After ${formatCurrency(uiState.portfolio.shorts.sumOf { it.liability })} owed on short sales",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Tabs
            TabRow(selectedTabIndex = uiState.selectedTab) {
                Tab(
                    selected = uiState.selectedTab == 0,
                    onClick = { viewModel.setSelectedTab(0) },
                    text = { Text("Holdings") }
                )
                Tab(
                    selected = uiState.selectedTab == 1,
                    onClick = { viewModel.setSelectedTab(1) },
                    text = { Text("Allocation") }
                )
                Tab(
                    selected = uiState.selectedTab == 2,
                    onClick = { viewModel.setSelectedTab(2) },
                    text = { Text("Performance") }
                )
            }

            if (uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else {
                when (uiState.selectedTab) {
                    0 -> HoldingsList(
                        holdings = uiState.portfolio.holdings,
                        onEdit = { holding ->
                            selectedHolding = holding
                            showEditDialog = true
                        },
                        onUpdatePrice = { holding ->
                            selectedHolding = holding
                            showPriceDialog = true
                        },
                        onUseQuotesAgain = { holding -> viewModel.useQuotesAgain(holding.holding.symbol) },
                        shorts = uiState.portfolio.shorts,
                        onUpdateShortPrice = { pricingShort = it },
                        onUseShortQuotesAgain = { viewModel.useQuotesAgain(it.symbol) },
                        onShortTrades = { showShortTrades = true }
                            .takeIf { uiState.shortTrades.sales.isNotEmpty() }
                    )
                    1 -> AllocationChart(
                        uiState.assetAllocation,
                        uiState.rebalance,
                        AllocationActions(
                            setTarget = viewModel::setTarget,
                            setMinTrade = viewModel::setMinTrade,
                            setTargetMode = viewModel::setTargetMode,
                            setClassTarget = viewModel::setClassTarget,
                            setAssetClass = viewModel::setAssetClass
                        )
                    )
                    2 -> PerformanceTabContent(performanceViewModel)
                }
            }
        }
    }

    if (showAddDialog) {
        AddHoldingDialog(
            accounts = uiState.investmentAccounts,
            onDismiss = { showAddDialog = false },
            onConfirm = { accountId, symbol, name, shares, costBasis, acquiredDate, purpose, notes, paidFromCash ->
                viewModel.addHolding(accountId, symbol, name, shares, costBasis, acquiredDate, purpose, notes, paidFromCash)
                showAddDialog = false
            }
        )
    }

    if (showEditDialog && selectedHolding != null) {
        EditHoldingDialog(
            holding = selectedHolding!!,
            onDismiss = { showEditDialog = false },
            onConfirm = { updated ->
                viewModel.updateHolding(updated)
                showEditDialog = false
            },
            onDelete = { confirmDeleteHolding = true },
            onManageLots = {
                showEditDialog = false
                showLotsDialog = true
            }
        )
    }

    if (confirmDeleteHolding && selectedHolding != null) {
        com.financeapp.ui.components.ConfirmDeleteDialog(
            title = "Delete ${selectedHolding!!.holding.symbol}?",
            message = "Its purchase lots, dividends and performance history are deleted. This can't be undone. " +
                "Recorded sales and the account's transactions are kept.",
            onConfirm = {
                viewModel.deleteHolding(selectedHolding!!.holding.id)
                confirmDeleteHolding = false
                showEditDialog = false
            },
            onDismiss = { confirmDeleteHolding = false }
        )
    }

    if (showPriceDialog && selectedHolding != null) {
        UpdatePriceDialog(
            symbol = selectedHolding!!.holding.symbol,
            currentPrice = selectedHolding!!.currentPrice,
            onDismiss = { showPriceDialog = false },
            onConfirm = { price ->
                viewModel.updatePrice(selectedHolding!!.holding.symbol, price)
                showPriceDialog = false
            }
        )
    }

    pricingShort?.let { short ->
        UpdatePriceDialog(
            symbol = short.symbol,
            currentPrice = short.currentPrice,
            onDismiss = { pricingShort = null },
            onConfirm = { price ->
                viewModel.updatePrice(short.symbol, price)
                pricingShort = null
            }
        )
    }

    if (showShortTrades) {
        ShortTradesDialog(
            trades = uiState.shortTrades,
            accountNames = uiState.investmentAccounts.toMap(),
            onUndoSale = viewModel::undoShortSale,
            onUndoCover = viewModel::undoShortCover,
            onDismiss = { showShortTrades = false }
        )
    }

    if (showLotsDialog && selectedHolding != null) {
        val lotsFlow = remember(selectedHolding!!.holding.id) {
            viewModel.observeLots(selectedHolding!!.holding.id)
        }
        val lots by lotsFlow.collectAsState(initial = emptyList())
        val salesFlow = remember(selectedHolding!!.holding.id) {
            viewModel.observeSales(selectedHolding!!.holding.id)
        }
        val sales by salesFlow.collectAsState(initial = emptyList())
        // Recomputed whenever this holding's lots or sales change (TODO 3.6).
        val washAdjustments by produceState(emptyMap(), lots, sales) {
            value = viewModel.washSaleAdjustments()
        }
        val analytics = remember(lots, selectedHolding!!.currentPrice, washAdjustments) {
            buildLotAnalytics(lots, selectedHolding!!.currentPrice, washAdjustments)
        }
        ManageLotsDialog(
            holding = selectedHolding!!.holding,
            analytics = analytics,
            onDismiss = { showLotsDialog = false },
            onAddLot = { date, purpose, shares, costBasis, notes, paidFromCash ->
                viewModel.addLot(selectedHolding!!.holding.id, date, purpose, shares, costBasis, notes, paidFromCash)
            },
            onUpdateLot = { lot, date, purpose, shares, costBasis, notes ->
                viewModel.updateLot(lot, date, purpose, shares, costBasis, notes)
            },
            onDeleteLot = { lotId ->
                viewModel.deleteLot(lotId)
            },
            sales = sales,
            onSell = { sale ->
                viewModel.sellShares(
                    selectedHolding!!.holding.id, sale.date, sale.shares, sale.proceeds, sale.lotId, sale.depositToCash
                )
            },
            onUndoSale = { saleId -> viewModel.undoSale(saleId) },
            onSetLotCovered = { lotId, covered -> viewModel.setLotCovered(lotId, covered) }
        )
    }
}

/** On a holding with shares whose purchase date is unknown (TODO 0.44b). */
internal const val HOLDING_DATE_UNKNOWN_NOTE = "Purchase date unknown: enter it in Manage Lots"

@Composable
private fun HoldingsList(
    holdings: List<HoldingWithPrice>,
    onEdit: (HoldingWithPrice) -> Unit,
    onUpdatePrice: (HoldingWithPrice) -> Unit,
    onUseQuotesAgain: (HoldingWithPrice) -> Unit,
    shorts: List<ShortPosition> = emptyList(),
    onUpdateShortPrice: (ShortPosition) -> Unit = {},
    onUseShortQuotesAgain: (ShortPosition) -> Unit = {},
    /** Opens the short trades; null when there are none (TODO 3.7). */
    onShortTrades: (() -> Unit)? = null
) {
    if (holdings.isEmpty() && onShortTrades == null) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No holdings yet. Tap + to add one.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        LazyColumn {
            items(holdings) { holding ->
                HoldingItem(
                    holding = holding,
                    onEdit = { onEdit(holding) },
                    onUpdatePrice = { onUpdatePrice(holding) },
                    onUseQuotesAgain = { onUseQuotesAgain(holding) }
                )
            }
            items(shorts) { short ->
                ShortPositionItem(short, { onUpdateShortPrice(short) }, { onUseShortQuotesAgain(short) })
            }
            if (onShortTrades != null) item {
                TextButton(onClick = onShortTrades, modifier = Modifier.padding(8.dp)) { Text("Short trades") }
            }
        }
    }
}

@Composable
private fun HoldingItem(
    holding: HoldingWithPrice,
    onEdit: () -> Unit,
    onUpdatePrice: () -> Unit,
    onUseQuotesAgain: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }

    ListItem(
        headlineContent = {
            Text(
                text = holding.holding.symbol,
                fontWeight = FontWeight.Bold
            )
        },
        supportingContent = {
            Column {
                Text(holding.holding.name ?: "")
                Text(
                    "${formatHoldingShares(holding.holding.shares)} shares @ ${holding.currentPrice?.let { formatCurrency(it) } ?: "—"}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (holding.isManualPrice) ManualPriceLabel()
                Text(
                    holding.accountName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (holding.hasUnknownLotDate) {
                    Text(
                        HOLDING_DATE_UNKNOWN_NOTE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = holding.marketValue?.let { formatCurrency(it) } ?: "—",
                    fontWeight = FontWeight.Bold
                )
                val gainLoss = holding.gainLoss
                val gainLossPercent = holding.gainLossPercent
                Text(
                    text = if (gainLoss != null && gainLossPercent != null) {
                        "${formatCurrency(gainLoss)} (${String.format(Locale.ROOT, "%.2f", gainLossPercent)}%)"
                    } else "—",
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        gainLoss == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        gainLoss >= 0 -> Color(0xFF4CAF50)
                        else -> Color(0xFFF44336)
                    }
                )
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Edit") },
                            onClick = {
                                showMenu = false
                                onEdit()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Update Price") },
                            onClick = {
                                showMenu = false
                                onUpdatePrice()
                            }
                        )
                        if (holding.isManualPrice) {
                            DropdownMenuItem(
                                text = { Text("Use quotes again") },
                                onClick = {
                                    showMenu = false
                                    onUseQuotesAgain()
                                }
                            )
                        }
                    }
                }
            }
        }
    )
    HorizontalDivider()
}

/** What the Allocation tab can change (TODO 3.4, 3.8). */
private class AllocationActions(
    val setTarget: (symbol: String, basisPoints: Int?) -> Unit,
    val setMinTrade: (cents: Long) -> Unit,
    val setTargetMode: (TargetMode) -> Unit,
    val setClassTarget: (AssetClass, basisPoints: Int?) -> Unit,
    val setAssetClass: (symbol: String, AssetClass) -> Unit
)

/** A target being edited: what it is called, its current value and where a new one goes. */
private class TargetEdit(val name: String, val currentBasisPoints: Int?, val save: (Int?) -> Unit)

@Composable
private fun AllocationChart(
    allocation: List<AssetAllocation>,
    plan: RebalancePlan,
    actions: AllocationActions
) {
    if (allocation.isEmpty() && plan.rows.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text("No holdings to display")
        }
        return
    }

    val colors = listOf(
        Color(0xFF2196F3), Color(0xFF4CAF50), Color(0xFFFFC107),
        Color(0xFFFF5722), Color(0xFF9C27B0), Color(0xFF00BCD4),
        Color(0xFF795548), Color(0xFF607D8B)
    )
    var editingTarget by remember { mutableStateOf<TargetEdit?>(null) }
    var editingMinTrade by remember { mutableStateOf(false) }
    var editingAssetClass by remember { mutableStateOf<RebalanceRow?>(null) }
    val byClass = plan.mode == TargetMode.ASSET_CLASS

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag(ALLOCATION_LIST_TAG)
    ) {
        // Pie chart (holdings only; uninvested cash is listed under Targets & Rebalancing)
        if (allocation.isNotEmpty()) item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(180.dp)) {
                    var startAngle = -90f
                    allocation.forEachIndexed { index, item ->
                        val sweep = (item.percentage / 100 * 360).toFloat()
                        drawArc(
                            color = colors[index % colors.size],
                            startAngle = startAngle,
                            sweepAngle = sweep,
                            useCenter = true,
                            topLeft = Offset.Zero,
                            size = Size(size.width, size.height)
                        )
                        startAngle += sweep
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Legend
        items(allocation.size) { index ->
            val item = allocation[index]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .padding(end = 8.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(colors[index % colors.size])
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = item.symbol,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "${String.format(Locale.ROOT, "%.1f", item.percentage)}%",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = formatCurrency(item.marketValue),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        // Targets and rebalancing (TODO 3.4)
        item {
            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider()
            Text(
                text = "Targets & Rebalancing",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !byClass,
                    onClick = { actions.setTargetMode(TargetMode.SYMBOL) },
                    label = { Text("By symbol") }
                )
                FilterChip(
                    selected = byClass,
                    onClick = { actions.setTargetMode(TargetMode.ASSET_CLASS) },
                    label = { Text("By asset class") }
                )
            }
            val hint = when {
                !plan.hasTargets && byClass -> "Set a target % for each asset class to see the trades that rebalance the portfolio."
                !plan.hasTargets -> "Set a target % for each holding (and for cash, if you keep some) to see the trades that rebalance the portfolio."
                !plan.isComplete -> "Targets add up to ${formatBasisPoints(plan.targetTotalBasisPoints)}. " +
                    "Make them total 100% to see trades."
                else -> null
            }
            if (hint != null) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (byClass) {
                Text(
                    text = "Within a class, trades are split across its holdings in proportion to their current value.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (plan.cashCents != 0L) {
                Text(
                    text = "Percentages include ${formatCurrency(plan.cashCents)} of uninvested cash in the investment accounts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (plan.minTradeCents > 0) "Minimum trade: ${formatCurrency(plan.minTradeCents)}" else "No minimum trade",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { editingMinTrade = true }) {
                    Icon(Icons.Default.Edit, contentDescription = "Set minimum trade")
                }
            }
        }
        if (byClass) {
            plan.classes.forEach { classRow ->
                item(key = "class-${classRow.assetClass.name}") {
                    AssetClassRowItem(classRow, onEdit = {
                        editingTarget = TargetEdit(classRow.assetClass.label, classRow.targetBasisPoints) { basisPoints ->
                            actions.setClassTarget(classRow.assetClass, basisPoints)
                        }
                    })
                }
                items(classRow.members, key = { "member-${it.symbol}" }) { row ->
                    ClassMemberRowItem(row, classRow.assetClass, onEditClass = { editingAssetClass = row })
                }
            }
        } else {
            items(plan.rows, key = { it.symbol }) { row ->
                RebalanceRowItem(row, onEdit = {
                    editingTarget = TargetEdit(row.displayName, row.targetBasisPoints) { basisPoints ->
                        actions.setTarget(row.symbol, basisPoints)
                    }
                })
            }
        }
    }

    if (editingMinTrade) {
        MinTradeDialog(
            currentCents = plan.minTradeCents,
            onDismiss = { editingMinTrade = false },
            onSave = { cents ->
                actions.setMinTrade(cents)
                editingMinTrade = false
            }
        )
    }

    editingTarget?.let { edit ->
        TargetDialog(
            name = edit.name,
            currentBasisPoints = edit.currentBasisPoints,
            onDismiss = { editingTarget = null },
            onSave = { basisPoints ->
                edit.save(basisPoints)
                editingTarget = null
            }
        )
    }

    editingAssetClass?.let { row ->
        val current = plan.classes.firstOrNull { c -> c.members.any { it.symbol == row.symbol } }?.assetClass
            ?: AssetClass.DEFAULT
        AssetClassDialog(
            symbol = row.symbol,
            current = current,
            onDismiss = { editingAssetClass = null },
            onSave = { assetClass ->
                actions.setAssetClass(row.symbol, assetClass)
                editingAssetClass = null
            }
        )
    }
}

/** The tag on [assetClass]'s choice in the asset class dialog. */
internal fun assetClassOptionTag(assetClass: AssetClass) = "assetClassOption_${assetClass.name}"

/** What a trade reads as: a buy or sale for a holding or class, a change in cash for cash. */
private fun tradeLabel(trade: Long, isCash: Boolean, held: Boolean = false): String = when {
    isCash && trade < 0 -> "Invest ${formatCurrency(-trade)}"
    isCash && trade > 0 -> "Add ${formatCurrency(trade)} to cash"
    isCash -> "No change"
    held -> "Hold"
    trade > 0 -> "Buy ${formatCurrency(trade)}"
    trade < 0 -> "Sell ${formatCurrency(-trade)}"
    else -> "On target"
}

@Composable
private fun tradeColor(trade: Long): Color = when {
    trade > 0 -> Color(0xFF4CAF50)
    trade < 0 -> Color(0xFFF44336)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun percentText(percent: Double) = "${String.format(Locale.ROOT, "%.1f", percent)}%"

@Composable
private fun AssetClassRowItem(row: AssetClassRow, onEdit: () -> Unit) {
    val target = row.targetBasisPoints?.let { "Target ${formatBasisPoints(it)}" } ?: "No target"
    val drift = row.driftPercent?.let { " · Drift ${String.format(Locale.ROOT, "%+.1f", it)} pts" } ?: ""
    val unplaced = if (row.unplacedCents > 0) {
        " · No ${row.assetClass.label} holding to buy yet: set a holding's asset class to ${row.assetClass.label}, " +
            "or the ${formatCurrency(row.unplacedCents)} stays in cash"
    } else ""
    ListItem(
        headlineContent = { Text(row.assetClass.label, fontWeight = FontWeight.Bold) },
        supportingContent = {
            Text(
                "Now ${percentText(row.currentPercent)} (${formatCurrency(row.marketValueCents)}) · $target$drift$unplaced",
                style = MaterialTheme.typography.bodySmall
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                row.suggestedTradeCents?.let { trade ->
                    Text(
                        text = tradeLabel(trade, isCash = row.assetClass == AssetClass.CASH),
                        fontWeight = FontWeight.Bold,
                        color = tradeColor(trade)
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Set target for ${row.assetClass.label}")
                }
            }
        }
    )
}

@Composable
private fun ClassMemberRowItem(row: RebalanceRow, assetClass: AssetClass, onEditClass: () -> Unit) {
    val kind = if (row.isCash) "Uninvested cash" else "Asset class ${assetClass.label}"
    val held = row.tradeCents?.takeIf { row.belowMinimum }?.let { skipped ->
        " · ${if (skipped > 0) "Buy" else "Sell"} ${formatCurrency(abs(skipped))} is under the minimum trade"
    } ?: ""
    ListItem(
        modifier = Modifier.padding(start = 24.dp),
        headlineContent = { Text(row.displayName, fontWeight = FontWeight.Medium) },
        supportingContent = {
            Text("Now ${percentText(row.currentPercent)} · $kind$held", style = MaterialTheme.typography.bodySmall)
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                row.suggestedTradeCents?.let { trade ->
                    Text(
                        text = tradeLabel(trade, row.isCash, row.belowMinimum),
                        fontWeight = FontWeight.Bold,
                        color = tradeColor(trade)
                    )
                }
                if (!row.isCash) {
                    IconButton(onClick = onEditClass) {
                        Icon(Icons.Default.Edit, contentDescription = "Set asset class for ${row.symbol}")
                    }
                }
            }
        }
    )
}

@Composable
private fun AssetClassDialog(symbol: String, current: AssetClass, onDismiss: () -> Unit, onSave: (AssetClass) -> Unit) {
    var selected by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Asset class for $symbol") },
        text = {
            Column {
                AssetClass.entries.forEach { assetClass ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected == assetClass, role = Role.RadioButton) { selected = assetClass }
                            .testTag(assetClassOptionTag(assetClass))
                    ) {
                        RadioButton(selected = selected == assetClass, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(assetClass.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(selected) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

internal const val ALLOCATION_LIST_TAG = "allocationList"

private fun formatBasisPoints(basisPoints: Int): String =
    "${String.format(Locale.ROOT, "%.2f", basisPoints / 100.0)}%"

@Composable
private fun RebalanceRowItem(row: RebalanceRow, onEdit: () -> Unit) {
    val now = "Now ${String.format(Locale.ROOT, "%.1f", row.currentPercent)}%"
    val target = row.targetBasisPoints?.let { "Target ${formatBasisPoints(it)}" } ?: "No target"
    val drift = row.driftPercent?.let { " · Drift ${String.format(Locale.ROOT, "%+.1f", it)} pts" } ?: ""
    val held = row.tradeCents?.takeIf { row.belowMinimum }?.let { skipped ->
        " · ${if (skipped > 0) "Buy" else "Sell"} ${formatCurrency(abs(skipped))} is under the minimum trade"
    } ?: ""
    ListItem(
        headlineContent = { Text(row.displayName, fontWeight = FontWeight.Medium) },
        supportingContent = { Text("$now · $target$drift$held", style = MaterialTheme.typography.bodySmall) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val trade = row.suggestedTradeCents
                if (trade != null) {
                    Text(
                        text = tradeLabel(trade, row.isCash, row.belowMinimum),
                        fontWeight = FontWeight.Bold,
                        color = tradeColor(trade)
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Set target for ${row.displayName}")
                }
            }
        }
    )
}

/** The cash row reads "Cash"; a holding reads as its symbol. */
private val RebalanceRow.displayName: String get() = if (isCash) "Cash" else symbol

@Composable
private fun MinTradeDialog(currentCents: Long, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    var text by remember { mutableStateOf(if (currentCents > 0) formatCentsToDecimal(currentCents) else "") }
    // Blank means no minimum.
    val cents = if (text.isBlank()) 0L else parseDecimalToCents(text)?.takeIf { it >= 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Minimum trade") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Trades smaller than this are held instead of suggested. Leave blank for no minimum.",
                    style = MaterialTheme.typography.bodySmall
                )
                AmountField(value = text, onValueChange = { text = it }, label = "Minimum trade amount")
            }
        },
        confirmButton = {
            TextButton(onClick = { cents?.let(onSave) }, enabled = cents != null) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun TargetDialog(name: String, currentBasisPoints: Int?, onDismiss: () -> Unit, onSave: (Int?) -> Unit) {
    var text by remember {
        mutableStateOf(currentBasisPoints?.let { formatCentsToDecimal(it.toLong()) } ?: "")
    }
    // Two-decimal percentages map onto basis points exactly as dollars map onto cents.
    val basisPoints = parseDecimalToCents(text)?.takeIf { it in 0..Rebalancing.FULL_BASIS_POINTS.toLong() }?.toInt()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Target for $name") },
        text = {
            PercentageField(
                value = text,
                onValueChange = { text = it },
                label = "Target %",
                allowNegative = false
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(basisPoints) }, enabled = basisPoints != null) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (currentBasisPoints != null) {
                    TextButton(onClick = { onSave(null) }) { Text("Clear Target") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddHoldingDialog(
    accounts: List<Pair<Long, String>>,
    onDismiss: () -> Unit,
    onConfirm: (Long, String, String?, Double, Long, LocalDate, String?, String?, Boolean) -> Unit
) {
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull()?.first ?: 0L) }
    var symbol by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var shares by remember { mutableStateOf("") }
    var costBasis by remember { mutableStateOf("") }
    var purpose by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    val defaultDate = remember {
        Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    }
    var acquiredDate by remember { mutableStateOf(defaultDate) }
    var accountExpanded by remember { mutableStateOf(false) }
    var paidFromCash by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Holding") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (accounts.isEmpty()) {
                    Text(
                        "No investment accounts found. Create an investment account first.",
                        color = MaterialTheme.colorScheme.error
                    )
                } else {
                    ExposedDropdownMenuBox(
                        expanded = accountExpanded,
                        onExpandedChange = { accountExpanded = it }
                    ) {
                        OutlinedTextField(
                            value = accounts.find { it.first == selectedAccountId }?.second ?: "",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Account") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = accountExpanded) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            )
                        ExposedDropdownMenu(
                            expanded = accountExpanded,
                            onDismissRequest = { accountExpanded = false }
                        ) {
                            accounts.forEach { (id, accountName) ->
                                DropdownMenuItem(
                                    text = { Text(accountName) },
                                    onClick = {
                                        selectedAccountId = id
                                        accountExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = symbol,
                        onValueChange = { symbol = it.uppercase() },
                        label = { Text("Symbol *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = shares,
                        onValueChange = { shares = it },
                        label = { Text("Shares *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = costBasis,
                        onValueChange = { costBasis = it },
                        label = { Text("Total Cost Basis *") },
                        prefix = { Text("$") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    DatePickerField(
                        selectedDate = acquiredDate,
                        onDateSelected = { acquiredDate = it },
                        label = "Lot Acquired Date",
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = purpose,
                        onValueChange = { purpose = it },
                        label = { Text("Lot Purpose / Notes") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Internal Notes") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp)
                    )

                    PaidFromCashCheckbox(checked = paidFromCash, onCheckedChange = { paidFromCash = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val sharesValue = parsePositiveShares(shares) ?: return@TextButton
                    val costValue = parseNonNegativeCents(costBasis) ?: return@TextButton
                    onConfirm(
                        selectedAccountId,
                        symbol,
                        name.ifBlank { null },
                        sharesValue,
                        costValue,
                        acquiredDate,
                        purpose.ifBlank { null },
                        notes.ifBlank { null },
                        paidFromCash
                    )
                },
                enabled = accounts.isNotEmpty() && symbol.isNotBlank() &&
                    parsePositiveShares(shares) != null && parseNonNegativeCents(costBasis) != null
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

@Composable
private fun EditHoldingDialog(
    holding: HoldingWithPrice,
    onDismiss: () -> Unit,
    onConfirm: (com.financeapp.domain.model.Holding) -> Unit,
    onDelete: () -> Unit,
    onManageLots: () -> Unit
) {
    var name by remember { mutableStateOf(holding.holding.name ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${holding.holding.symbol}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Total Shares: ${formatHoldingShares(holding.holding.shares)}",
                    style = MaterialTheme.typography.bodyMedium
                )

                Text(
                    text = "Total Cost Basis: ${formatCurrency(holding.adjustedCostBasis)}",
                    style = MaterialTheme.typography.bodyMedium
                )

                Text(
                    text = "Manage individual lots to adjust totals.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(onClick = onManageLots) {
                    Icon(Icons.Default.List, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Manage Lots")
                }

                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Delete Holding")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val updated = holding.holding.copy(
                        name = name.ifBlank { null }
                    )
                    onConfirm(updated)
                }
            ) {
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

@Composable
private fun UpdatePriceDialog(
    symbol: String,
    currentPrice: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    var price by remember {
        mutableStateOf(currentPrice?.let { formatCentsToDecimal(it) } ?: "")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update Price: $symbol") },
        text = {
            OutlinedTextField(
                value = price,
                onValueChange = { price = it },
                label = { Text("Price per Share") },
                prefix = { Text("$") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val priceValue = parsePositiveCents(price) ?: return@TextButton
                    onConfirm(priceValue)
                },
                enabled = parsePositiveCents(price) != null
            ) {
                Text("Update")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}


