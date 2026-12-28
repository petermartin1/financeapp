package com.financeapp.ui.reports

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.*
import com.financeapp.domain.model.Positions
import com.financeapp.domain.reporting.expandSpendingDetailLines
import com.financeapp.domain.reporting.rootCategoryId
import com.financeapp.domain.reporting.buildTaxSummary
import com.financeapp.domain.reporting.taxSummaryCsv
import com.financeapp.domain.reporting.taxSummaryFileName
import com.financeapp.domain.reporting.incomeExpenseCsv
import com.financeapp.domain.reporting.netWorthCsv
import com.financeapp.domain.reporting.netWorthFileName
import com.financeapp.domain.reporting.reportFileName
import com.financeapp.domain.reporting.spendingReportCsv
import com.financeapp.domain.reporting.buildCapitalGainsReport
import com.financeapp.domain.reporting.capitalGainsCsv
import com.financeapp.domain.reporting.capitalGainsFileName
import com.financeapp.domain.reporting.capitalGainsTxf
import com.financeapp.domain.reporting.capitalGainsTxfFileName
import com.financeapp.domain.reporting.buildYearOverYear
import com.financeapp.domain.reporting.expandSpendingLines
import com.financeapp.domain.reporting.previousYearRange
import com.financeapp.domain.reporting.yearOverYearCsv
import com.financeapp.domain.reporting.buildCategoryComparison
import com.financeapp.domain.reporting.categoryComparisonCsv
import com.financeapp.domain.reporting.categoryPathName
import com.financeapp.SaveOutcome
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.TagRepository
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.reporting.computeNetWorth
import com.financeapp.domain.reporting.monthEndNetWorthHistory
import com.financeapp.domain.reporting.incomeExpenseByMonth
import com.financeapp.domain.reporting.isExpenseLine
import com.financeapp.domain.reporting.incomeExpenseDetailByMonth
import com.financeapp.ui.launchReporting
import com.financeapp.ui.error.AppErrorBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

class ReportsViewModel(
    private val transactionRepository: TransactionRepository,
    private val accountRepository: AccountRepository,
    private val categoryRepository: CategoryRepository,
    private val tagRepository: TagRepository,
    private val investmentRepository: InvestmentRepository? = null,
    /** Portfolio snapshots value past months' holdings; without them holdings are taken at today's value. */
    private val performanceRepository: PerformanceRepository? = null,
    private val today: () -> LocalDate = {
        Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    }
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(ReportsUiState())
    val uiState: StateFlow<ReportsUiState> = _uiState.asStateFlow()

    init {
        loadReport()
        // The VM lives for the whole session, so rebuild the report whenever transactions change
        // elsewhere (M18); drop(1) skips the current value, which the load above already covers.
        scope.launch {
            transactionRepository.transactionChanges.drop(1).collect { loadReport() }
        }
        // Likewise for category edits, e.g. a category newly marked tax-related (TODO 2.4).
        scope.launch {
            categoryRepository.getAllCategories().drop(1).collect { loadReport() }
        }
        // A sale recorded elsewhere changes the open capital-gains report (TODO 3.2), and holdings and
        // prices change net worth; a sale that deposits its proceeds is also caught by transactionChanges above.
        investmentRepository?.let { investments ->
            scope.launch {
                investments.observeChanges().drop(1).collect {
                    if (_uiState.value.selectedType in INVESTMENT_REPORTS) loadReport()
                }
            }
        }
    }

    /** The month today falls in, which is still unfinished. */
    val currentMonth: YearMonth get() = today().let { YearMonth(it.year, it.month) }

    /** Rebuilds the open report; the screen calls it when opened, to catch changes nothing above reports (e.g. a closed account). */
    fun refresh() = loadReport()

    fun setReportType(type: ReportType) {
        // An export result belongs to the tab it was made on.
        _uiState.value = _uiState.value.copy(
            selectedType = type, selectedSpendingCategoryId = null, selectedIncomeExpenseMonth = null, exportMessage = null
        )
        loadReport()
    }

    fun setPeriod(period: ReportPeriod) {
        val state = _uiState.value
        // Custom starts as this year to date until the user picks dates.
        val customRange = if (period == ReportPeriod.CUSTOM) {
            state.customRange ?: today().let { ReportDateRange(LocalDate(it.year, 1, 1), it) }
        } else {
            state.customRange
        }
        _uiState.value = state.copy(
            selectedPeriod = period, customRange = customRange, selectedSpendingCategoryId = null,
            selectedIncomeExpenseMonth = null, exportMessage = null
        )
        loadReport()
    }

    /** Selects the Custom period with these inclusive dates (swapped if given in reverse). */
    fun setCustomRange(start: LocalDate, end: LocalDate) {
        _uiState.value = _uiState.value.copy(
            selectedPeriod = ReportPeriod.CUSTOM,
            customRange = ReportDateRange(minOf(start, end), maxOf(start, end)),
            selectedSpendingCategoryId = null,
            selectedIncomeExpenseMonth = null,
            exportMessage = null
        )
        loadReport()
    }

    // The in-flight load. A newer load cancels it, so a slow load for an old period/type can't
    // finish last and overwrite the current report (M17).
    private var loadJob: Job? = null

    private fun loadReport() {
        val state = _uiState.value
        _uiState.value = state.copy(isLoading = true)

        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val (startDate, endDate) = calculateDateRange(state)
                // The dates an export's file is named after; All Time has no meaningful bounds.
                fun exportRange(start: LocalDate) =
                    if (state.selectedPeriod == ReportPeriod.ALL_TIME) null else ReportDateRange(start, endDate)

                when (state.selectedType) {
                    ReportType.SPENDING_BY_CATEGORY -> {
                        val report = loadSpendingReport(startDate, endDate)
                        _uiState.value = _uiState.value.copy(
                            spendingReport = report,
                            reportRange = exportRange(startDate),
                            selectedSpendingCategoryId = _uiState.value.selectedSpendingCategoryId
                                ?.takeIf { report.detailLinesByCategory.containsKey(it) },
                            isLoading = false
                        )
                    }
                    ReportType.INCOME_VS_EXPENSES -> {
                        // Bars are calendar months, so the window starts on the 1st of its first
                        // month: a rolling start (e.g. Nov 6) would draw a part-month as "Nov" (0.21).
                        // A custom range keeps the exact days the user chose.
                        val monthStart = if (state.selectedPeriod == ReportPeriod.CUSTOM) startDate
                            else LocalDate(startDate.year, startDate.month, 1)
                        val report = loadIncomeExpenseReport(monthStart, endDate)
                        _uiState.value = _uiState.value.copy(
                            incomeExpenseReport = report,
                            reportRange = exportRange(monthStart),
                            selectedIncomeExpenseMonth = _uiState.value.selectedIncomeExpenseMonth
                                ?.takeIf { report.detailByMonth.containsKey(it) },
                            isLoading = false
                        )
                    }
                    ReportType.TAX_SUMMARY -> {
                        val report = loadTaxSummary(ReportDateRange(startDate, endDate))
                        _uiState.value = _uiState.value.copy(
                            taxSummaryReport = report,
                            isLoading = false
                        )
                    }
                    ReportType.CAPITAL_GAINS -> {
                        val report = loadCapitalGains(ReportDateRange(startDate, endDate))
                        _uiState.value = _uiState.value.copy(
                            capitalGainsReport = report,
                            isLoading = false
                        )
                    }
                    ReportType.YEAR_OVER_YEAR -> {
                        // All Time has no "year before" to compare with; the screen asks for a period.
                        val report = if (state.selectedPeriod == ReportPeriod.ALL_TIME) YearOverYearReport()
                            else loadYearOverYear(ReportDateRange(startDate, endDate))
                        _uiState.value = _uiState.value.copy(
                            yearOverYearReport = report,
                            isLoading = false
                        )
                    }
                    ReportType.CATEGORY_COMPARISON -> {
                        // Calendar-month columns, aligned like Income vs Expenses.
                        val monthStart = if (state.selectedPeriod == ReportPeriod.CUSTOM) startDate
                            else LocalDate(startDate.year, startDate.month, 1)
                        val loaded = loadCategoryComparison(state, monthStart, endDate)
                        _uiState.value = _uiState.value.copy(
                            categoryComparisonReport = loaded.report,
                            comparisonCategoryOptions = loaded.options,
                            comparisonCategoryIds = loaded.selectedIds,
                            reportRange = exportRange(monthStart),
                            isLoading = false
                        )
                    }
                    ReportType.NET_WORTH -> {
                        val report = loadNetWorthReport(startDate, endDate)
                        _uiState.value = _uiState.value.copy(
                            netWorthReport = report,
                            isLoading = false
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(isLoading = false)
                AppErrorBus.report("Couldn't load the report. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Please try again.")}", e)
            }
        }
    }

    private fun calculateDateRange(state: ReportsUiState): Pair<LocalDate, LocalDate> {
        val now = today()
        return when (state.selectedPeriod) {
            // "All time" must cover every transaction, including imports older than the old
            // hardcoded 2000-01-01 floor and any future-dated/scheduled entries (R25).
            ReportPeriod.ALL_TIME -> LocalDate(1970, 1, 1) to now.plus(100, DateTimeUnit.YEAR)
            ReportPeriod.LAST_YEAR -> LocalDate(now.year - 1, 1, 1) to LocalDate(now.year - 1, 12, 31)
            ReportPeriod.CUSTOM -> {
                val range = state.customRange ?: ReportDateRange(LocalDate(now.year, 1, 1), now)
                range.start to range.end
            }
            ReportPeriod.ONE_MONTH, ReportPeriod.THREE_MONTHS, ReportPeriod.SIX_MONTHS, ReportPeriod.ONE_YEAR ->
                now.minus(state.selectedPeriod.months, DateTimeUnit.MONTH) to now
        }
    }

    private suspend fun loadSpendingReport(startDate: LocalDate, endDate: LocalDate): SpendingReport {
        val transactions = transactionRepository.getTransactionsWithDetailsByDateRange(startDate, endDate).first()

        val categories = categoryRepository.getAllCategories().first()
        val categoriesById = categories.associateBy { it.id }
        val categoryNames = categories.associate { it.id to it.name }

        // Expand split transactions into their per-category lines so a split purchase is reported
        // under each split's category instead of the parent's.
        val splitsByTransactionId =
            transactionRepository.getSplitsByTransactionIds(transactions.map { it.transaction.id })

        // Spending = the lines Income vs Expenses counts as expenses, so the two totals agree:
        // everything in an expense category, with refunds reducing it, plus uncategorized outflows.
        // Income- and transfer-typed categories are left out.
        val categoryTypes = categories.associate { it.id to it.type }
        val spendingLines = expandSpendingDetailLines(transactions, splitsByTransactionId)
            .filter { isExpenseLine(it.categoryId, it.lineAmountCents, categoryTypes) }

        // The pie below is aggregated from these same lines, so a slice always sums to its
        // drill-down list. Subcategory lines roll up under their top-level category (M21); each
        // line keeps its own categoryId so the drill-down can name the subcategory.
        val parentIdOf = { id: Long -> categoriesById[id]?.parentId?.takeIf { it in categoriesById } }
        val detailLinesByCategory = spendingLines
            .groupBy { line -> line.categoryId?.let { rootCategoryId(it, parentIdOf) } ?: 0L }
            .mapValues { (_, lines) -> lines.sortedByDescending { it.source.transaction.date } }

        val spentByCategory = detailLinesByCategory.mapValues { (_, lines) -> -lines.sumOf { it.lineAmountCents } }
        val totalSpent = spentByCategory.values.sum()
        // A category refunded more than it spent is a credit: a negative amount that lowers the total
        // but has no share. Shares are of the money spent in the other categories, so they add up to 100%.
        val spentBeforeCredits = spentByCategory.values.filter { it > 0 }.sum()

        val categorySpending = spentByCategory.map { (categoryKey, amount) ->
            val categoryName = if (categoryKey == 0L) "Uncategorized" else categoryNames[categoryKey] ?: "Uncategorized"
            val percentage = if (amount > 0) (amount.toFloat() / spentBeforeCredits) * 100 else 0f
            CategorySpending(
                categoryId = categoryKey,
                categoryName = categoryName,
                amount = amount,
                percentage = percentage
            )
        }.sortedByDescending { it.amount }

        return SpendingReport(
            categorySpending = categorySpending,
            totalSpent = totalSpent,
            detailLinesByCategory = detailLinesByCategory,
            categoryNames = categoryNames
        )
    }

    private suspend fun loadIncomeExpenseReport(startDate: LocalDate, endDate: LocalDate): IncomeExpenseReport {
        val detailed = transactionRepository.getTransactionsWithDetailsByDateRange(startDate, endDate).first()
        val transactions = detailed.map { it.transaction }
        val splitsByTransactionId = transactionRepository.getSplitsByTransactionIds(transactions.map { it.id })
        val categories = categoryRepository.getAllCategories().first()
        val categoryTypes = categories.associate { it.id to it.type }

        // Classified by category type with splits expanded, so transfer-categorized movements
        // (e.g. unlinked credit-card payments) and refunds don't inflate income/expenses (H9).
        val monthlyTrends = incomeExpenseByMonth(transactions, splitsByTransactionId, categoryTypes)

        val totalIncome = monthlyTrends.sumOf { it.income }
        val totalExpenses = monthlyTrends.sumOf { it.expenses }

        return IncomeExpenseReport(
            monthlyTrends = monthlyTrends,
            totalIncome = totalIncome,
            totalExpenses = totalExpenses,
            detailByMonth = incomeExpenseDetailByMonth(detailed, splitsByTransactionId, categoryTypes),
            categoryNames = categories.associate { it.id to it.name }
        )
    }

    private suspend fun loadTaxSummary(range: ReportDateRange): TaxSummaryReport {
        val transactions = transactionRepository.getTransactionsWithDetailsByDateRange(range.start, range.end).first()
        val splitsByTransactionId =
            transactionRepository.getSplitsByTransactionIds(transactions.map { it.transaction.id })
        val categories = categoryRepository.getAllCategories().first()
        return buildTaxSummary(range, expandSpendingDetailLines(transactions, splitsByTransactionId), categories)
    }

    /** The period beside the same dates a year earlier (TODO 2.6). */
    private suspend fun loadYearOverYear(current: ReportDateRange): YearOverYearReport {
        val previous = previousYearRange(current)
        val currentTxns = transactionRepository.getTransactionsByDateRange(current.start, current.end).first()
        val previousTxns = transactionRepository.getTransactionsByDateRange(previous.start, previous.end).first()
        val splits = transactionRepository.getSplitsByTransactionIds((currentTxns + previousTxns).map { it.id })
        return buildYearOverYear(
            current, previous,
            expandSpendingLines(currentTxns, splits),
            expandSpendingLines(previousTxns, splits),
            categoryRepository.getAllCategories().first()
        )
    }

    private class LoadedComparison(
        val report: CategoryComparisonReport,
        val options: List<ComparisonCategoryOption>,
        val selectedIds: List<Long>
    )

    /**
     * The Compare Categories report (TODO 2.7) for the categories picked in [state], from
     * [start] to [end]. All Time runs from the first transaction's month to the last one's. Picked
     * categories that no longer exist (or are now transfer-typed) are dropped from the selection.
     */
    private suspend fun loadCategoryComparison(state: ReportsUiState, start: LocalDate, end: LocalDate): LoadedComparison {
        val categories = categoryRepository.getAllCategories().first()
        val byId = categories.associateBy { it.id }
        val comparable = categories.filter { it.type != CategoryType.TRANSFER }
        val options = comparable
            .map { ComparisonCategoryOption(it.id, categoryPathName(it, byId), it.type) }
            .sortedBy { it.name.lowercase() }
        val comparableIds = comparable.map { it.id }.toSet()
        val selectedIds = state.comparisonCategoryIds.filter { it in comparableIds }
        if (selectedIds.isEmpty()) return LoadedComparison(CategoryComparisonReport(), options, selectedIds)

        val transactions = transactionRepository.getTransactionsByDateRange(start, end).first()
        val range = if (state.selectedPeriod == ReportPeriod.ALL_TIME) {
            val dates = transactions.map { it.date }
            if (dates.isEmpty()) return LoadedComparison(CategoryComparisonReport(), options, selectedIds)
            ReportDateRange(dates.min(), dates.max())
        } else ReportDateRange(start, end)
        val splits = transactionRepository.getSplitsByTransactionIds(transactions.map { it.id })
        return LoadedComparison(
            buildCategoryComparison(range, transactions, splits, categories, selectedIds),
            options,
            selectedIds
        )
    }

    /** Adds a category to the Compare Categories report (TODO 2.7); one already there is ignored. */
    fun addComparisonCategory(categoryId: Long) {
        val state = _uiState.value
        if (categoryId in state.comparisonCategoryIds) return
        _uiState.value = state.copy(comparisonCategoryIds = state.comparisonCategoryIds + categoryId, exportMessage = null)
        loadReport()
    }

    /** Takes a category out of the Compare Categories report. */
    fun removeComparisonCategory(categoryId: Long) {
        val state = _uiState.value
        if (categoryId !in state.comparisonCategoryIds) return
        _uiState.value = state.copy(comparisonCategoryIds = state.comparisonCategoryIds - categoryId, exportMessage = null)
        loadReport()
    }

    /**
     * Saves the shown tax summary as CSV through [save] (which asks where), and sets
     * [ReportsUiState.exportMessage] to what happened; a cancelled save clears it (TODO 2.4).
     */
    fun exportTaxSummary(save: (content: String, filename: String) -> SaveOutcome) {
        val report = _uiState.value.taxSummaryReport
        val range = report.range ?: return
        saveExport(save, taxSummaryCsv(report), taxSummaryFileName(range), "Couldn't save the tax summary.")
    }

    /**
     * Saves the report on screen as CSV through [save] (TODO 2.5), like [exportTaxSummary]. Does
     * nothing while it loads or when the report is empty.
     */
    fun exportReport(save: (content: String, filename: String) -> SaveOutcome) {
        val state = _uiState.value
        if (state.isLoading) return
        val failed = "Couldn't save the report."
        when (state.selectedType) {
            ReportType.TAX_SUMMARY -> exportTaxSummary(save)
            ReportType.SPENDING_BY_CATEGORY -> state.spendingReport.takeIf { it.categorySpending.isNotEmpty() }?.let {
                saveExport(save, spendingReportCsv(it), reportFileName("spending", state.reportRange), failed)
            }
            ReportType.INCOME_VS_EXPENSES -> state.incomeExpenseReport.takeIf { it.monthlyTrends.isNotEmpty() }?.let {
                saveExport(save, incomeExpenseCsv(it), reportFileName("income-vs-expenses", state.reportRange), failed)
            }
            ReportType.NET_WORTH -> state.netWorthReport.takeIf { it.history.isNotEmpty() }?.let {
                saveExport(save, netWorthCsv(it), netWorthFileName(it), failed)
            }
            ReportType.CAPITAL_GAINS -> exportCapitalGains(save)
            ReportType.YEAR_OVER_YEAR -> state.yearOverYearReport.takeIf { !it.isEmpty }?.let {
                saveExport(save, yearOverYearCsv(it), reportFileName("year-over-year", it.current), failed)
            }
            ReportType.CATEGORY_COMPARISON -> state.categoryComparisonReport.takeIf { !it.isEmpty }?.let {
                saveExport(save, categoryComparisonCsv(it), reportFileName("category-comparison", state.reportRange), failed)
            }
        }
    }

    private fun saveExport(
        save: (content: String, filename: String) -> SaveOutcome,
        content: String,
        filename: String,
        failedMessage: String
    ) {
        val outcome = try {
            save(content, filename)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SaveOutcome.FAILED
        }
        _uiState.value = _uiState.value.copy(
            exportMessage = when (outcome) {
                SaveOutcome.SAVED -> "Saved $filename"
                SaveOutcome.FAILED -> failedMessage
                SaveOutcome.CANCELLED -> null
            }
        )
    }

    private val _identicalSymbols = MutableStateFlow(IdenticalSymbolsUiState())
    /** The symbols treated as substantially identical for wash sales, loaded with the capital-gains report (TODO 3.6). */
    val identicalSymbols: StateFlow<IdenticalSymbolsUiState> = _identicalSymbols.asStateFlow()

    /** Treats [symbols] as substantially identical; the repository's change feed reloads the report (TODO 3.6). */
    fun addIdenticalSymbols(symbols: Set<String>) {
        val investments = investmentRepository ?: return
        scope.launchReporting("treat the symbols as identical") { investments.addIdenticalSymbolGroup(symbols) }
    }

    /** Stops treating the symbols of [group] as identical (TODO 3.6). */
    fun removeIdenticalSymbols(group: List<String>) {
        val investments = investmentRepository ?: return
        scope.launchReporting("remove the group") { group.firstOrNull()?.let { investments.removeIdenticalSymbolGroup(it) } }
    }

    private suspend fun loadCapitalGains(range: ReportDateRange): CapitalGainsReport {
        val investments = investmentRepository ?: return CapitalGainsReport(range = range)
        val identical = loadIdenticalSymbols(investments)
        _identicalSymbols.value = identical
        val sales = investments.getAllSales()
        val otherGains = investments.getOtherGains()
        if (sales.isEmpty() && otherGains.isEmpty()) return CapitalGainsReport(range = range)
        // By id rather than getAllAccounts(), whose cached list can still be empty right after start-up.
        val accountNames = (sales.map { it.accountId } + otherGains.map { it.accountId }).distinct()
            .associateWith { accountRepository.getAccountById(it)?.name.orEmpty() }
        // Lots still held can be wash-sale replacements (TODO 3.6).
        return buildCapitalGainsReport(
            range, sales, accountNames, investments.getAllHeldLots(), otherGains, investments.getShortTrades().sales, identical.groups
        )
    }

    /**
     * Marks the sale row [saleId] as having its basis reported to the IRS on Form 1099-B (Form
     * 8949 box A/D) or not (box B/E), then reloads the report (TODO 3.6).
     */
    fun setSaleCovered(saleId: Long, covered: Boolean) {
        val investments = investmentRepository ?: return
        scope.launch {
            try {
                investments.setSaleCovered(saleId, covered)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppErrorBus.report("Couldn't change the sale's Form 8949 box.", e)
                return@launch
            }
            loadReport()
        }
    }

    /** Marks the sale row [saleId] as having no Form 1099-B (Form 8949 box C/F) or not, then reloads the report (TODO 3.6). */
    fun setSaleNoForm1099B(saleId: Long, none: Boolean) {
        val investments = investmentRepository ?: return
        scope.launchReporting("change the sale's Form 8949 box") {
            investments.setSaleNoForm1099B(saleId, none)
            loadReport()
        }
    }

    /**
     * Saves the shown capital-gains report as a TXF file for tax software through [save] (TODO
     * 3.6). A TXF file is imported into one tax year's return, so a report with sales from more
     * than one year isn't saved and [ReportsUiState.exportMessage] says why.
     */
    fun exportCapitalGainsTxf(save: (content: String, filename: String) -> SaveOutcome) {
        val report = _uiState.value.capitalGainsReport
        val range = report.range ?: return
        if (report.years.isEmpty()) return
        if (report.years.size > 1) {
            _uiState.value = _uiState.value.copy(
                exportMessage = "TXF holds one tax year. Pick Last Year or dates within one year."
            )
            return
        }
        saveExport(save, capitalGainsTxf(report, today()), capitalGainsTxfFileName(range), "Couldn't save the TXF file.")
    }

    /**
     * Saves the shown capital-gains report as CSV through [save] (which asks where), and sets
     * [ReportsUiState.exportMessage] to what happened; a cancelled save clears it (TODO 3.2).
     */
    fun exportCapitalGains(save: (content: String, filename: String) -> SaveOutcome) {
        val report = _uiState.value.capitalGainsReport
        val range = report.range ?: return
        val filename = capitalGainsFileName(range)
        val outcome = try {
            save(capitalGainsCsv(report), filename)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SaveOutcome.FAILED
        }
        _uiState.value = _uiState.value.copy(
            exportMessage = when (outcome) {
                SaveOutcome.SAVED -> "Saved $filename"
                SaveOutcome.FAILED -> "Couldn't save the capital gains report."
                SaveOutcome.CANCELLED -> null
            }
        )
    }

    fun selectSpendingCategory(categoryKey: Long) {
        val current = _uiState.value.selectedSpendingCategoryId
        _uiState.value = _uiState.value.copy(
            selectedSpendingCategoryId = if (current == categoryKey) null else categoryKey
        )
    }

    fun clearSpendingSelection() {
        _uiState.value = _uiState.value.copy(selectedSpendingCategoryId = null)
    }

    /** Opens [month]'s income and expense lines in the Income vs Expenses report, or closes it if open (TODO 2.7). */
    fun selectIncomeExpenseMonth(month: YearMonth) {
        val current = _uiState.value.selectedIncomeExpenseMonth
        _uiState.value = _uiState.value.copy(selectedIncomeExpenseMonth = if (current == month) null else month)
    }

    fun clearIncomeExpenseSelection() {
        _uiState.value = _uiState.value.copy(selectedIncomeExpenseMonth = null)
    }

    /** Saves an edit from the drill-down panel, then rebuilds the report (same path as search). */
    fun editTransaction(
        txn: Transaction,
        categoryId: Long?,
        memo: String?,
        date: LocalDate,
        isCleared: Boolean,
        tagIds: List<Long>,
        splits: List<SplitItem>? = null,
        /** Signed cents; a change follows the 0.44c rules in the repository. */
        amount: Long = txn.amount
    ) {
        scope.launchReporting("save the transaction") {
            val updated = txn.copy(
                amount = amount,
                categoryId = categoryId,
                memo = memo?.ifBlank { null },
                date = date,
                isCleared = isCleared
            )
            transactionRepository.saveTransactionEdit(updated, tagIds, splits)
            accountRepository.notifyBalancesChanged()
            loadReport()
        }
    }

    fun deleteTransaction(id: Long) {
        scope.launchReporting("delete the transaction") {
            transactionRepository.deleteTransaction(id)
            accountRepository.notifyBalancesChanged()
            loadReport()
        }
    }

    suspend fun getTagsForTransaction(transactionId: Long): List<Long> =
        tagRepository.getTagsForTransaction(transactionId).map { it.id }

    fun cleanup() {
        scope.cancel()
    }

    private companion object {
        /** Reports that depend on holdings, sales or prices. */
        val INVESTMENT_REPORTS = setOf(ReportType.CAPITAL_GAINS, ReportType.NET_WORTH)
    }

    /**
     * Net worth at each month-end from the period start (at least 12 months, and never before the
     * first transaction) up to the current month, whose point is today's net worth (0.26). A period
     * that ends before this month (Last Year, a past custom range) stops at its last month-end.
     *
     * A past month-end is the accounts' transaction balances as of that day, plus holdings valued at
     * the last portfolio snapshot on or before it. With no such snapshot the holdings are taken at
     * today's value, since no price history exists for that month.
     */
    private suspend fun loadNetWorthReport(periodStart: LocalDate, periodEnd: LocalDate): NetWorthReport {
        val accounts = accountRepository.getAccountsWithBalances().first()
        val (holdings, shorts) = investmentRepository?.getPositions()?.first() ?: Positions(emptyList())
        val now = today()
        val transactions = transactionRepository
            .getTransactionsByDateRange(LocalDate(1970, 1, 1), now.plus(100, DateTimeUnit.YEAR)).first()
        val snapshots = performanceRepository?.getPortfolioSnapshots(0L, Long.MAX_VALUE)?.first().orEmpty()

        return NetWorthReport(
            history = monthEndNetWorthHistory(accounts, holdings, transactions, snapshots, periodStart, periodEnd, now, shorts = shorts),
            // Includes investment holdings, not just transaction balances (H8).
            currentNetWorth = computeNetWorth(accounts, holdings, shorts)
        )
    }
}

data class ReportsUiState(
    val selectedType: ReportType = ReportType.SPENDING_BY_CATEGORY,
    val selectedPeriod: ReportPeriod = ReportPeriod.ONE_MONTH,
    /** The dates of [ReportPeriod.CUSTOM]; set once Custom is first chosen, then kept. */
    val customRange: ReportDateRange? = null,
    val spendingReport: SpendingReport = SpendingReport(emptyList(), 0),
    val incomeExpenseReport: IncomeExpenseReport = IncomeExpenseReport(emptyList(), 0, 0),
    val netWorthReport: NetWorthReport = NetWorthReport(emptyList(), 0),
    val taxSummaryReport: TaxSummaryReport = TaxSummaryReport(),
    val yearOverYearReport: YearOverYearReport = YearOverYearReport(),
    val categoryComparisonReport: CategoryComparisonReport = CategoryComparisonReport(),
    /** The categories picked for Compare Categories, in the order they were added (TODO 2.7). */
    val comparisonCategoryIds: List<Long> = emptyList(),
    /** Every category that can be compared (all but transfer-typed ones), by name. */
    val comparisonCategoryOptions: List<ComparisonCategoryOption> = emptyList(),
    val capitalGainsReport: CapitalGainsReport = CapitalGainsReport(),
    /** The result of the last export on the current tab, shown beside its button; null = nothing to say. */
    val exportMessage: String? = null,
    /** The dates the spending / income-vs-expenses / comparison report covers, for export file names; null = All Time. */
    val reportRange: ReportDateRange? = null,
    val isLoading: Boolean = true,
    /** Drill-down selection: key into detailLinesByCategory (0L = Uncategorized); null = none. */
    val selectedSpendingCategoryId: Long? = null,
    /** The Income vs Expenses month whose lines are shown (key into detailByMonth); null = none. */
    val selectedIncomeExpenseMonth: YearMonth? = null
)

/** A category the Compare Categories report can show; [name] is "Parent: Child" for a subcategory. */
data class ComparisonCategoryOption(val id: Long, val name: String, val type: CategoryType)
