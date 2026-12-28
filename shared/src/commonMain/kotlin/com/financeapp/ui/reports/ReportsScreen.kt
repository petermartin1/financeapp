package com.financeapp.ui.reports

import com.financeapp.ui.components.formatCurrency
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.*
import com.financeapp.domain.reporting.SpendingDetailLine
import com.financeapp.ui.components.charts.*
import com.financeapp.ui.components.forms.DatePickerField
import com.financeapp.ui.transactions.EditTransactionDialog
import kotlinx.coroutines.launch
import kotlinx.datetime.YearMonth
import com.financeapp.SaveOutcome

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreen(
    viewModel: ReportsViewModel,
    onBack: () -> Unit,
    /** Asks where to save an exported report and writes it (a report's CSV). */
    onSaveFile: (content: String, filename: String) -> SaveOutcome = { _, _ -> SaveOutcome.CANCELLED }
) {
    val uiState by viewModel.uiState.collectAsState()
    LaunchedEffect(viewModel) { viewModel.refresh() }
    // Kept here, not in the report's view: a reload replaces that view with a spinner, which would close the dialog.
    val identicalSymbols by viewModel.identicalSymbols.collectAsState()
    var showIdentical by remember { mutableStateOf(false) }
    if (showIdentical) {
        IdenticalSymbolsDialog(
            identicalSymbols,
            onAdd = viewModel::addIdenticalSymbols,
            onRemove = viewModel::removeIdenticalSymbols,
            onDismiss = { showIdentical = false }
        )
    }
    // CSV export of the report on screen (TODO 2.5); the tax summary and capital gains have their own buttons.
    val canExport = !uiState.isLoading && when (uiState.selectedType) {
        ReportType.SPENDING_BY_CATEGORY -> uiState.spendingReport.categorySpending.isNotEmpty()
        ReportType.INCOME_VS_EXPENSES -> uiState.incomeExpenseReport.monthlyTrends.isNotEmpty()
        ReportType.NET_WORTH -> uiState.netWorthReport.history.isNotEmpty()
        ReportType.TAX_SUMMARY -> false
        ReportType.CAPITAL_GAINS -> false
        ReportType.YEAR_OVER_YEAR -> !uiState.yearOverYearReport.isEmpty
        ReportType.CATEGORY_COMPARISON -> !uiState.categoryComparisonReport.isEmpty
    }

    val monthNames = listOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reports") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (canExport) {
                        uiState.exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        TextButton(onClick = { viewModel.exportReport(onSaveFile) }) { Text("Export CSV") }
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
            // Report type selector
            ScrollableTabRow(
                selectedTabIndex = ReportType.entries.indexOf(uiState.selectedType),
                modifier = Modifier.fillMaxWidth()
            ) {
                ReportType.entries.forEach { type ->
                    Tab(
                        selected = uiState.selectedType == type,
                        onClick = { viewModel.setReportType(type) },
                        text = { Text(type.displayName) }
                    )
                }
            }

            // Period selector (scrolls, so every chip stays reachable in a narrow window)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReportPeriod.entries.forEach { period ->
                    FilterChip(
                        selected = uiState.selectedPeriod == period,
                        onClick = { viewModel.setPeriod(period) },
                        label = { Text(period.displayName) }
                    )
                }
            }

            val customRange = uiState.customRange
            if (uiState.selectedPeriod == ReportPeriod.CUSTOM && customRange != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DatePickerField(
                        selectedDate = customRange.start,
                        onDateSelected = { viewModel.setCustomRange(it, customRange.end) },
                        label = "From",
                        modifier = Modifier.weight(1f),
                        maxDate = customRange.end
                    )
                    DatePickerField(
                        selectedDate = customRange.end,
                        onDateSelected = { viewModel.setCustomRange(customRange.start, it) },
                        label = "To",
                        modifier = Modifier.weight(1f),
                        minDate = customRange.start
                    )
                }
            }

            if (uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else {
                when (uiState.selectedType) {
                    ReportType.SPENDING_BY_CATEGORY -> SpendingByCategoryReport(
                        report = uiState.spendingReport,
                        selectedCategoryKey = uiState.selectedSpendingCategoryId,
                        viewModel = viewModel
                    )
                    ReportType.INCOME_VS_EXPENSES -> IncomeVsExpensesReport(
                        report = uiState.incomeExpenseReport,
                        monthNames = monthNames,
                        selectedMonth = uiState.selectedIncomeExpenseMonth,
                        viewModel = viewModel
                    )
                    ReportType.NET_WORTH -> NetWorthReportView(
                        report = uiState.netWorthReport,
                        monthNames = monthNames
                    )
                    ReportType.TAX_SUMMARY -> TaxSummaryReportView(
                        report = uiState.taxSummaryReport,
                        exportMessage = uiState.exportMessage,
                        onExport = { viewModel.exportTaxSummary(onSaveFile) }
                    )
                    ReportType.CAPITAL_GAINS -> CapitalGainsReportView(
                        report = uiState.capitalGainsReport,
                        exportMessage = uiState.exportMessage,
                        onExport = { viewModel.exportCapitalGains(onSaveFile) },
                        onExportTxf = { viewModel.exportCapitalGainsTxf(onSaveFile) },
                        onSetCovered = viewModel::setSaleCovered,
                        onSetNoForm1099B = viewModel::setSaleNoForm1099B,
                        identicalSymbols = identicalSymbols,
                        onEditIdentical = { showIdentical = true }
                    )
                    ReportType.YEAR_OVER_YEAR -> YearOverYearReportView(uiState.yearOverYearReport)
                    ReportType.CATEGORY_COMPARISON -> CategoryComparisonReportView(
                        report = uiState.categoryComparisonReport,
                        selectedIds = uiState.comparisonCategoryIds,
                        options = uiState.comparisonCategoryOptions,
                        monthNames = monthNames,
                        currentMonth = viewModel.currentMonth,
                        onAdd = viewModel::addComparisonCategory,
                        onRemove = viewModel::removeComparisonCategory
                    )
                }
            }
        }
    }
}

@Composable
private fun SpendingByCategoryReport(
    report: SpendingReport,
    selectedCategoryKey: Long?,
    viewModel: ReportsViewModel
) {
    if (report.categorySpending.isEmpty()) {
        EmptyReportMessage("No spending data for this period")
        return
    }

    var showAllCategories by remember { mutableStateOf(false) }
    var transactionToEdit by remember { mutableStateOf<TransactionWithDetails?>(null) }
    var editTagIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    val coroutineScope = rememberCoroutineScope()

    val selectedIndex = report.categorySpending
        .indexOfFirst { it.categoryId == selectedCategoryKey }
        .takeIf { it >= 0 }
    val selectedSpending = selectedIndex?.let { report.categorySpending[it] }
    val selectedLines = selectedCategoryKey?.let { report.detailLinesByCategory[it] }.orEmpty()

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Pie chart
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "Spending Distribution",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    CategorySpendingPieChart(
                        categorySpending = report.categorySpending,
                        selectedIndex = selectedIndex,
                        onSliceClick = { index ->
                            viewModel.selectSpendingCategory(report.categorySpending[index].categoryId)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(300.dp)
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        "Total: ${formatCurrency(report.totalSpent)}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Drill-down panel for the selected slice
        if (selectedSpending != null) {
            item {
                DrillDownHeader(
                    spending = selectedSpending,
                    lines = selectedLines,
                    onClear = { viewModel.clearSpendingSelection() }
                )
            }
            // No item keys: two splits of one transaction can share id+category, so positional
            // identity is the only always-unique choice here.
            items(selectedLines) { line ->
                SpendingDetailRow(
                    line = line,
                    // Name the subcategory a line rolled up from; lines in the parent itself need none.
                    subcategoryName = line.categoryId
                        ?.takeIf { it != selectedCategoryKey }
                        ?.let { report.categoryNames[it] },
                    onClick = {
                        coroutineScope.launch {
                            editTagIds = viewModel.getTagsForTransaction(line.source.transaction.id)
                            transactionToEdit = line.source
                        }
                    }
                )
            }
        }

        // Category list
        items(spendingCategoryRows(report.categorySpending, showAllCategories, selectedCategoryKey)) { item ->
            CategorySpendingItem(
                item = item,
                color = spendingColor(report.categorySpending.indexOf(item)),
                selected = item.categoryId == selectedCategoryKey,
                onClick = { viewModel.selectSpendingCategory(item.categoryId) }
            )
        }
        if (report.categorySpending.size > COLLAPSED_CATEGORY_ROWS) {
            item {
                TextButton(onClick = { showAllCategories = !showAllCategories }) {
                    Text(
                        if (showAllCategories) "Show top $COLLAPSED_CATEGORY_ROWS"
                        else "Show all ${report.categorySpending.size} categories"
                    )
                }
            }
        }
    }

    transactionToEdit?.let { txn ->
        ReportTransactionEditDialog(txn, editTagIds, viewModel, onDone = { transactionToEdit = null })
    }
}

/** Edits a drill-down line's transaction (same reuse pattern as GlobalSearchDialog). */
@Composable
private fun ReportTransactionEditDialog(
    txn: TransactionWithDetails,
    tagIds: List<Long>,
    viewModel: ReportsViewModel,
    onDone: () -> Unit
) {
    EditTransactionDialog(
        transaction = txn,
        onDismiss = onDone,
        onSave = { categoryId, memo, date, isCleared, newTagIds, splits, amount ->
            viewModel.editTransaction(txn.transaction, categoryId, memo, date, isCleared, newTagIds, splits, amount)
            onDone()
        },
        onDelete = {
            viewModel.deleteTransaction(txn.transaction.id)
            onDone()
        },
        initialTagIds = tagIds
    )
}

/** The color of the [index]th largest category, in both the pie and the list under it. */
private fun spendingColor(index: Int): Color = ChartColors.CategoryPalette[index % ChartColors.CategoryPalette.size]

@Composable
private fun CategorySpendingPieChart(
    categorySpending: List<CategorySpending>,
    selectedIndex: Int?,
    onSliceClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    // Largest first, so leaving out net refunds (which have no slice) keeps the indexes aligned with the list.
    val chartData = categorySpending.takeWhile { it.amount > 0 }.mapIndexed { index, item ->
        PieChartData(
            label = item.categoryName,
            value = item.amount.toFloat() / 100f,
            color = spendingColor(index)
        )
    }

    PieChart(
        data = chartData,
        modifier = modifier,
        showLegend = true,
        showLabels = false,
        onSliceClick = onSliceClick,
        selectedIndex = selectedIndex?.takeIf { it < chartData.size }
    )
}

@Composable
private fun DrillDownHeader(
    spending: CategorySpending,
    lines: List<SpendingDetailLine>,
    onClear: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                spending.categoryName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                drillDownSummary(spending.amount, lines),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onClear) {
            Icon(Icons.Default.Close, contentDescription = "Clear selection")
        }
    }
}

@Composable
private fun SpendingDetailRow(
    line: SpendingDetailLine,
    subcategoryName: String?,
    onClick: () -> Unit,
    /** The amount shown; spending shows money out as positive and a refund as negative. */
    amountCents: Long = -line.lineAmountCents
) {
    val txn = line.source.transaction
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    line.source.payeeName ?: txn.importedName ?: "—",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${txn.date.monthNumber}/${txn.date.dayOfMonth}/${txn.date.year} · ${line.source.accountName}" +
                        subcategoryName?.let { " · $it" }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                txn.memo?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    formatCurrency(amountCents),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (line.isSplitPortion) {
                    Text(
                        "of ${formatCurrency(kotlin.math.abs(txn.amount))} split",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun CategorySpendingItem(
    item: CategorySpending,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .background(color, shape = MaterialTheme.shapes.small)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                item.categoryName,
                style = MaterialTheme.typography.bodyMedium
            )
            LinearProgressIndicator(
                progress = { item.percentage / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
                color = color
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                formatCurrency(item.amount),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "${item.percentage.toInt()}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun IncomeVsExpensesReport(
    report: IncomeExpenseReport,
    monthNames: List<String>,
    selectedMonth: YearMonth?,
    viewModel: ReportsViewModel
) {
    if (report.monthlyTrends.isEmpty()) {
        EmptyReportMessage("No transaction data for this period")
        return
    }

    var transactionToEdit by remember { mutableStateOf<TransactionWithDetails?>(null) }
    var editTagIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    val coroutineScope = rememberCoroutineScope()
    val openEditor = { line: SpendingDetailLine ->
        coroutineScope.launch {
            editTagIds = viewModel.getTagsForTransaction(line.source.transaction.id)
            transactionToEdit = line.source
        }
        Unit
    }

    // A bar tap opens its month below the chart, so scroll the month into view once it is open.
    val listState = rememberLazyListState()
    var scrollToMonth by remember { mutableStateOf<YearMonth?>(null) }
    LaunchedEffect(scrollToMonth, selectedMonth) {
        val target = scrollToMonth ?: return@LaunchedEffect
        if (target == selectedMonth) {
            // Items: summary, chart, then the months newest first; the open month's lines follow it.
            val position = report.monthlyTrends.reversed().indexOfFirst { YearMonth(it.year, it.month) == target }
            if (position >= 0) listState.animateScrollToItem(2 + position)
        }
        scrollToMonth = null
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Summary card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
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
                        Text("Total Income:")
                        Text(
                            formatCurrency(report.totalIncome),
                            color = Color(0xFF4CAF50),
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Total Expenses:")
                        Text(
                            formatCurrency(report.totalExpenses),
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Net:", fontWeight = FontWeight.Bold)
                        val net = report.totalIncome - report.totalExpenses
                        Text(
                            formatCurrency(net),
                            fontWeight = FontWeight.Bold,
                            color = if (net >= 0) Color(0xFF4CAF50) else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // Bar chart
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "Monthly Breakdown",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    MonthlyTrendsChart(
                        trends = report.monthlyTrends,
                        monthNames = monthNames,
                        selectedMonth = selectedMonth,
                        // Same drill-down as clicking the month's row (TODO 2.7).
                        onMonthClick = { month ->
                            if (month != selectedMonth) scrollToMonth = month
                            viewModel.selectIncomeExpenseMonth(month)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(350.dp)
                    )
                }
            }
        }

        // Monthly details; clicking a month lists the lines behind its bars (TODO 2.7).
        report.monthlyTrends.reversed().forEach { trend ->
            val month = YearMonth(trend.year, trend.month)
            val selected = month == selectedMonth
            item(key = "month-$month") {
                MonthlyTrendItem(trend, monthNames, selected, onClick = { viewModel.selectIncomeExpenseMonth(month) })
            }
            val detail = report.detailByMonth[month]
            if (selected && detail != null) {
                listOf(
                    Triple("Income", detail.income, detail.incomeTotal),
                    Triple("Expenses", detail.expenses, detail.expenseTotal)
                ).forEach { (title, lines, total) ->
                    if (lines.isNotEmpty()) {
                        item {
                            Text(
                                "$title · ${drillDownSummary(total, lines)}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 8.dp, top = 4.dp)
                            )
                        }
                        // Positional identity, as in the spending drill-down (splits can share ids).
                        items(lines) { line ->
                            SpendingDetailRow(
                                line = line,
                                subcategoryName = line.categoryId?.let { report.categoryNames[it] } ?: "Uncategorized",
                                onClick = { openEditor(line) },
                                // Income keeps its sign; expenses show money spent (a refund negative).
                                amountCents = if (title == "Income") line.lineAmountCents else -line.lineAmountCents
                            )
                        }
                    }
                }
            }
        }
    }

    transactionToEdit?.let { txn ->
        ReportTransactionEditDialog(txn, editTagIds, viewModel, onDone = { transactionToEdit = null })
    }
}

/**
 * Bar label for one month. Adds a short year ("Dec '25") when the bars span more than one year,
 * so e.g. a 1-year window doesn't show two bars both labeled "Dec" (0.21).
 */
internal fun monthlyTrendBarLabel(trend: MonthlyTrend, trends: List<MonthlyTrend>, monthNames: List<String>): String {
    val month = monthNames.getOrElse(trend.month - 1) { "?" }
    val spansYears = trends.any { it.year != trend.year }
    return if (spansYears) "$month '${(trend.year % 100).toString().padStart(2, '0')}" else month
}

@Composable
private fun MonthlyTrendsChart(
    trends: List<MonthlyTrend>,
    monthNames: List<String>,
    selectedMonth: YearMonth?,
    onMonthClick: (YearMonth) -> Unit,
    modifier: Modifier = Modifier
) {
    val chartData = trends.map { trend ->
        GroupedBarData(
            label = monthlyTrendBarLabel(trend, trends, monthNames),
            values = listOf(
                BarValue(
                    value = trend.income.toFloat() / 100f,
                    color = ChartColors.FinancePalette[0], // Green for income
                    legend = "Income"
                ),
                BarValue(
                    value = trend.expenses.toFloat() / 100f,
                    color = ChartColors.FinancePalette[1], // Red for expenses
                    legend = "Expenses"
                )
            )
        )
    }

    GroupedBarChart(
        data = chartData,
        modifier = modifier,
        showGrid = true,
        showLabels = true,
        showLegend = true,
        onGroupClick = { index -> trends.getOrNull(index)?.let { onMonthClick(YearMonth(it.year, it.month)) } },
        selectedGroupIndex = trends.indexOfFirst { YearMonth(it.year, it.month) == selectedMonth }.takeIf { it >= 0 }
    )
}

@Composable
private fun MonthlyTrendItem(
    trend: MonthlyTrend,
    monthNames: List<String>,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            else CardDefaults.cardColors()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                "${monthNames.getOrElse(trend.month - 1) { "?" }} ${trend.year}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Income", style = MaterialTheme.typography.bodySmall)
                    Text(
                        formatCurrency(trend.income),
                        color = Color(0xFF4CAF50),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Column {
                    Text("Expenses", style = MaterialTheme.typography.bodySmall)
                    Text(
                        formatCurrency(trend.expenses),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Net", style = MaterialTheme.typography.bodySmall)
                    Text(
                        formatCurrency(trend.net),
                        color = if (trend.net >= 0) Color(0xFF4CAF50) else MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun NetWorthReportView(
    report: NetWorthReport,
    monthNames: List<String>
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "Current Net Worth",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    formatCurrency(report.currentNetWorth),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (report.currentNetWorth >= 0)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.error
                )
            }
        }
        // Month-end history (0.26); a single point is no trend, so the chart needs two.
        if (report.history.size > 1) {
            ChartCard(title = "Month-end net worth") {
                SimpleLineChart(
                    labels = report.history.map { point ->
                        val name = monthNames[point.month - 1]
                        if (point.month == 1) "$name '${(point.year % 100).toString().padStart(2, '0')}" else name
                    },
                    values = report.history.map { it.netWorth / 100f },
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
            }
        }
    }
}

/** Tax-related categories with their totals, and a CSV export (TODO 2.4). */
@Composable
private fun TaxSummaryReportView(
    report: TaxSummaryReport,
    exportMessage: String?,
    onExport: () -> Unit
) {
    if (report.categories.isEmpty()) {
        EmptyReportMessage(
            "No tax-related transactions for this period.\n" +
                "Mark categories as tax-related with the Tax chip on the Categories screen."
        )
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    report.range?.let {
                        Text("${it.start} to ${it.end}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Tax-related income")
                        Text(formatCurrency(report.totalIncome), fontWeight = FontWeight.Bold)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Tax-related expenses")
                        Text(formatCurrency(report.totalExpenses), fontWeight = FontWeight.Bold)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = onExport) { Text("Export CSV") }
                        exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
        items(report.categories, key = { it.categoryId }) { category ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(category.categoryName, style = MaterialTheme.typography.bodyLarge)
                        val n = category.lines.size
                        Text(
                            "$n transaction" + if (n == 1) "" else "s",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // Shown as money in (income) or money spent (expenses), like the totals above.
                    val shown = if (category.type == CategoryType.INCOME) category.totalCents else -category.totalCents
                    Text(formatCurrency(shown), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * The warning over a capital-gains report with sales whose holding period starts at an unknown
 * purchase date (TODO 0.44b), or null when there are none.
 */
internal fun unknownPurchaseDateWarning(report: CapitalGainsReport): String? {
    val count = report.unknownDateSales.map { it.sale.id }.distinct().size
    if (count == 0) return null
    val sales = if (count == 1) "1 sale came from a lot whose purchase date is unknown, so whether it is"
    else "$count sales came from lots whose purchase date is unknown, so whether they are"
    return "$sales short- or long-term may be wrong. Enter the real date in the holding's Manage Lots; " +
        "if the sale used up the lot, undo the sale, enter the date, then record the sale again."
}

/**
 * The note on a capital-gains report that left out sales made in tax-advantaged accounts (TODO 3.6),
 * or null when there were none.
 */
internal fun taxAdvantagedSalesNote(report: CapitalGainsReport): String? = when (val count = report.taxAdvantagedSalesLeftOut) {
    0 -> null
    1 -> "1 sale in a tax-advantaged account (IRA/401k) isn't listed: it isn't taxable."
    else -> "$count sales in tax-advantaged accounts (IRA/401k) aren't listed: they aren't taxable."
}

/** A gain's dates on its row: bought and sold, or what happened instead (TODO 3.7). */
internal fun gainDatesText(gain: com.financeapp.domain.model.RealizedGain): String = when (gain.kind) {
    null -> "Bought ${gain.purchased} · Sold ${gain.sold}"
    com.financeapp.domain.model.OtherGainKind.COVER -> "Sold short ${gain.shortSold} · Covered ${gain.sold}"
    com.financeapp.domain.model.OtherGainKind.RETOFCAP -> "Bought ${gain.purchased} · Return of capital ${gain.sold}"
}

/**
 * A wash sale's line on its row (TODO 3.6): the disallowed loss, the shares bought back in taxable
 * accounts whose basis it was added to, and the part lost for good because the shares were bought
 * back in a tax-advantaged account.
 */
internal fun washSaleNote(gain: com.financeapp.domain.model.RealizedGain): String {
    fun shares(list: List<com.financeapp.domain.model.WashSaleReplacement>) = list.joinToString(", ") {
        "${com.financeapp.ui.investments.formatHoldingShares(it.shares)} ${it.symbol?.let { s -> "$s " }.orEmpty()}shares bought ${it.acquired}"
    }
    val (permanent, taxable) = gain.washReplacements.partition { it.permanent }
    val disallowed = formatCurrency(gain.washSaleDisallowed)
    return when {
        permanent.isEmpty() -> "Wash sale (W): $disallowed loss disallowed, added to the basis of ${shares(taxable)}"
        taxable.isEmpty() ->
            "Wash sale (W): $disallowed loss disallowed for good: bought back in a tax-advantaged account (${shares(permanent)})"
        else -> "Wash sale (W): $disallowed loss disallowed, ${formatCurrency(gain.washSaleDisallowed - gain.permanentlyDisallowed)} " +
            "added to the basis of ${shares(taxable)}; ${formatCurrency(gain.permanentlyDisallowed)} disallowed for good: " +
            "bought back in a tax-advantaged account (${shares(permanent)})"
    }
}

/**
 * Realized gains and losses from recorded sales, by tax year, split into short- and long-term,
 * with a CSV export (TODO 3.2). Each sale shows its Form 8949 box, with a switch for whether the
 * broker reported its basis to the IRS, and any wash-sale adjustment; the report also exports as
 * TXF for tax software (TODO 3.6).
 */
@Composable
private fun CapitalGainsReportView(
    report: CapitalGainsReport,
    exportMessage: String?,
    onExport: () -> Unit,
    onExportTxf: () -> Unit = {},
    onSetCovered: (saleId: Long, covered: Boolean) -> Unit = { _, _ -> },
    onSetNoForm1099B: (saleId: Long, none: Boolean) -> Unit = { _, _ -> },
    identicalSymbols: IdenticalSymbolsUiState = IdenticalSymbolsUiState(),
    onEditIdentical: () -> Unit = {}
) {
    if (report.years.isEmpty()) {
        EmptyReportMessage(
            "No sales in this period.\n" +
                (taxAdvantagedSalesNote(report) ?: "Record a sale from a holding on the Investments screen.")
        )
        return
    }

    @Composable
    fun TotalRow(label: String, cents: Long, bold: Boolean = true) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            Text(formatCurrency(cents), fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    report.range?.let {
                        Text("Sold ${it.start} to ${it.end}", style = MaterialTheme.typography.bodySmall)
                    }
                    TotalRow("Short-term gain or loss", report.shortTermGain)
                    TotalRow("Long-term gain or loss", report.longTermGain)
                    TotalRow("Net realized gain or loss", report.totalGain)
                    if (report.washSaleDisallowed > 0) {
                        TotalRow("Wash-sale losses disallowed", report.washSaleDisallowed, bold = false)
                    }
                    if (report.washSalePermanentlyDisallowed > 0) {
                        TotalRow("Disallowed for good (bought back in an IRA/401k)", report.washSalePermanentlyDisallowed, bold = false)
                    }
                    taxAdvantagedSalesNote(report)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    unknownPurchaseDateWarning(report)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = onExport) { Text("Export CSV") }
                        OutlinedButton(onClick = onExportTxf) { Text("Export TXF") }
                        exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    identicalSymbolsNote(identicalSymbols.groups)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = onEditIdentical) { Text("Identical Symbols") }
                }
            }
        }
        report.years.forEach { year ->
            item(key = "year-${year.year}") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("Tax year ${year.year}", style = MaterialTheme.typography.titleMedium)
                        TotalRow("Short-term", year.shortTermGain, bold = false)
                        TotalRow("Long-term", year.longTermGain, bold = false)
                    }
                }
            }
            items(year.sales, key = { it.key }) { gain ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${gain.sale.symbol} · ${com.financeapp.ui.investments.formatHoldingShares(gain.shares)} shares",
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                gainDatesText(gain) + " · ${gain.term.label}" +
                                    gain.accountName.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Proceeds ${formatCurrency(gain.proceeds)} · Cost ${formatCurrency(gain.costBasis)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (gain.basisAdjustment > 0) {
                                Text(
                                    "Cost includes ${formatCurrency(gain.basisAdjustment)} loss disallowed on an earlier wash sale" +
                                        (if (gain.acquired != gain.purchased) "; holding period from ${gain.acquired}" else ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (gain.dateUnknown) {
                                Text(
                                    "Purchase date unknown: short- or long-term may be wrong",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            gain.notes.forEach {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (gain.washSaleDisallowed > 0) {
                                Text(
                                    washSaleNote(gain),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    "Form 8949 box ${gain.box.name}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = gain.sale.covered,
                                        onCheckedChange = { onSetCovered(gain.sale.id, it) }
                                    )
                                    Text(
                                        "Basis reported to the IRS",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.clickable { onSetCovered(gain.sale.id, !gain.sale.covered) }
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = gain.sale.noForm1099B,
                                        onCheckedChange = { onSetNoForm1099B(gain.sale.id, it) }
                                    )
                                    Text(
                                        "No Form 1099-B",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.clickable { onSetNoForm1099B(gain.sale.id, !gain.sale.noForm1099B) }
                                    )
                                }
                            }
                        }
                        Text(formatCurrency(gain.gainLoss, showSign = true), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/** The period's income and expenses by category beside the same dates a year earlier (TODO 2.6). */
@Composable
private fun YearOverYearReportView(report: YearOverYearReport) {
    val current = report.current
    val previous = report.previous
    if (current == null || previous == null) {
        EmptyReportMessage("Pick a period to compare it with the same dates a year earlier.")
        return
    }
    if (report.isEmpty) {
        EmptyReportMessage("No income or expenses in ${current.start} to ${current.end} or a year earlier")
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${current.start} to ${current.end} vs ${previous.start} to ${previous.end}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    YearOverYearHeader()
                    YearOverYearLine("Income", report.currentIncome, report.previousIncome, higherIsBetter = true, bold = true)
                    YearOverYearLine("Expenses", report.currentExpenses, report.previousExpenses, higherIsBetter = false, bold = true)
                    HorizontalDivider()
                    YearOverYearLine("Net", report.currentNet, report.previousNet, higherIsBetter = true, bold = true)
                }
            }
        }
        listOf("Income" to report.income, "Expenses" to report.expenses).forEach { (title, rows) ->
            if (rows.isNotEmpty()) {
                item {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                items(rows, key = { "${it.type}-${it.categoryId}" }) { row ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            YearOverYearLine(
                                row.categoryName, row.currentCents, row.previousCents,
                                higherIsBetter = row.type == CategoryType.INCOME, bold = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun YearOverYearHeader() {
    Row(modifier = Modifier.fillMaxWidth()) {
        Spacer(modifier = Modifier.weight(1.5f))
        listOf("This period", "Year earlier", "Change").forEach {
            Text(
                it,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** One label with both periods' amounts and the change, colored by whether it is good news. */
@Composable
private fun YearOverYearLine(label: String, currentCents: Long, previousCents: Long, higherIsBetter: Boolean, bold: Boolean) {
    val change = currentCents - previousCents
    val weight = if (bold) FontWeight.Bold else FontWeight.Normal
    val changeColor = when {
        change == 0L -> MaterialTheme.colorScheme.onSurfaceVariant
        (change > 0) == higherIsBetter -> Color(0xFF4CAF50)
        else -> MaterialTheme.colorScheme.error
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1.5f), fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(formatCurrency(currentCents), modifier = Modifier.weight(1f), textAlign = TextAlign.End, fontWeight = weight)
        Text(formatCurrency(previousCents), modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(yearOverYearChangeText(change), color = changeColor, fontWeight = weight)
            Text(
                percentChange(currentCents, previousCents)?.let { yearOverYearPercentText(it) }
                    ?: if (currentCents == 0L) "" else "new",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** "+$10.00", "-$10.00" or "$0.00". */
internal fun yearOverYearChangeText(change: Long): String =
    if (change > 0) "+${formatCurrency(change)}" else formatCurrency(change)

/** "+25%", "-100%", "0%" (whole percent). */
internal fun yearOverYearPercentText(percent: Double): String {
    val rounded = kotlin.math.round(percent).toLong()
    return if (rounded > 0) "+$rounded%" else "$rounded%"
}

/**
 * Picked categories' monthly totals side by side (TODO 2.7): the picker, each category's total,
 * a grouped bar chart (one bar per category each month) and the months newest first.
 */
@Composable
private fun CategoryComparisonReportView(
    report: CategoryComparisonReport,
    selectedIds: List<Long>,
    options: List<ComparisonCategoryOption>,
    monthNames: List<String>,
    currentMonth: YearMonth,
    onAdd: (Long) -> Unit,
    onRemove: (Long) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        ComparisonCategoryPicker(selectedIds, options, onAdd, onRemove)
        when {
            selectedIds.isEmpty() ->
                EmptyReportMessage("Pick categories to compare their monthly totals side by side.")
            report.isEmpty -> EmptyReportMessage("No transactions for this period")
            else -> CategoryComparisonContent(report, monthNames, currentMonth)
        }
    }
}

@Composable
private fun ComparisonCategoryPicker(
    selectedIds: List<Long>,
    options: List<ComparisonCategoryOption>,
    onAdd: (Long) -> Unit,
    onRemove: (Long) -> Unit
) {
    val namesById = options.associate { it.id to it.name }
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        selectedIds.forEachIndexed { index, id ->
            val name = namesById[id] ?: return@forEachIndexed
            InputChip(
                selected = true,
                onClick = { onRemove(id) },
                label = { Text(name) },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(comparisonColor(index), shape = MaterialTheme.shapes.small)
                    )
                },
                trailingIcon = {
                    Icon(Icons.Default.Close, contentDescription = "Remove $name", modifier = Modifier.size(16.dp))
                }
            )
        }
        val remaining = options.filter { it.id !in selectedIds }
        Box {
            TextButton(onClick = { menuOpen = true }, enabled = remaining.isNotEmpty()) { Text("Add category") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                remaining.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.name) },
                        onClick = {
                            menuOpen = false
                            onAdd(option.id)
                        }
                    )
                }
            }
        }
    }
}

/** The color of the [index]th picked category, in its chip, total row and bars. */
private fun comparisonColor(index: Int): Color = ChartColors.DefaultPalette[index % ChartColors.DefaultPalette.size]

@Composable
private fun CategoryComparisonContent(report: CategoryComparisonReport, monthNames: List<String>, currentMonth: YearMonth) {
    val spansYears = report.months.first().year != report.months.last().year
    fun barLabel(month: YearMonth): String {
        val name = monthNames.getOrElse(month.month.ordinal) { "?" }
        return if (spansYears) "$name '${(month.year % 100).toString().padStart(2, '0')}" else name
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Each category's total over the period, with its monthly average.
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    report.series.forEachIndexed { index, series ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .background(comparisonColor(index), shape = MaterialTheme.shapes.small)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                series.name + if (series.type == CategoryType.INCOME) " (income)" else "",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Column(horizontalAlignment = Alignment.End) {
                                Text(formatCurrency(series.totalCents), fontWeight = FontWeight.Bold)
                                Text(
                                    "avg ${formatCurrency(report.monthlyAverageCents(series, currentMonth))}/mo",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // One group per month, one bar per category; the legend hides or shows a category.
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Monthly Comparison", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(16.dp))
                    GroupedBarChart(
                        data = report.months.mapIndexed { i, month ->
                            GroupedBarData(
                                label = barLabel(month),
                                values = report.series.mapIndexed { index, series ->
                                    BarValue(
                                        value = series.monthlyCents[i].toFloat() / 100f,
                                        color = comparisonColor(index),
                                        legend = series.name
                                    )
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth().height(350.dp),
                        showGrid = true,
                        showLabels = true,
                        showLegend = true
                    )
                }
            }
        }

        // The months newest first, each category's amount side by side.
        item {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Spacer(modifier = Modifier.weight(1f))
                report.series.forEach {
                    Text(
                        it.name,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.End,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        items(report.months.indices.reversed().toList(), key = { "month-${report.months[it]}" }) { i ->
            val month = report.months[i]
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${monthNames.getOrElse(month.month.ordinal) { "?" }} ${month.year}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    report.series.forEach { series ->
                        Text(
                            formatCurrency(series.monthlyCents[i]),
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.End
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyReportMessage(message: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

