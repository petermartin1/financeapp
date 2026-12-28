package com.financeapp.ui.investments

import com.financeapp.domain.time.toStoredMillis
import com.financeapp.ui.supervisedViewModelScope
import com.financeapp.ui.launchReporting

import com.financeapp.domain.model.*
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.service.PriceRefreshService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

/**
 * ViewModel for holding detail screen showing performance metrics
 */
class HoldingDetailViewModel(
    val holdingId: Long,
    private val investmentRepository: InvestmentRepository,
    private val performanceRepository: PerformanceRepository,
    private val priceRefreshService: PriceRefreshService
) {
    private val viewModelScope = supervisedViewModelScope()

    private val _holdingPerformance = MutableStateFlow<HoldingPerformance?>(null)
    val holdingPerformance: StateFlow<HoldingPerformance?> = _holdingPerformance.asStateFlow()

    // The holding itself, so the screen can show its symbol/name even when it has no price and
    // so no performance (TODO 0.57).
    private val _holding = MutableStateFlow<Holding?>(null)
    val holding: StateFlow<Holding?> = _holding.asStateFlow()

    private val _selectedTimeRange = MutableStateFlow(TimeRange.ONE_MONTH)
    val selectedTimeRange: StateFlow<TimeRange> = _selectedTimeRange.asStateFlow()

    private val _chartData = MutableStateFlow<PerformanceChartData?>(null)
    val chartData: StateFlow<PerformanceChartData?> = _chartData.asStateFlow()

    private val _dividends = MutableStateFlow<List<DividendEvent>>(emptyList())
    val dividends: StateFlow<List<DividendEvent>> = _dividends.asStateFlow()

    // The holding's price was typed in by hand, so quotes skip it until "Use quotes again" (TODO 0.44a).
    private val _isManualPrice = MutableStateFlow(false)
    val isManualPrice: StateFlow<Boolean> = _isManualPrice.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _lots = MutableStateFlow<List<HoldingLot>>(emptyList())
    val lots: StateFlow<List<HoldingLot>> = _lots.asStateFlow()

    /** Sales recorded for this holding, newest first (TODO 3.1). */
    val sales: StateFlow<List<LotSale>> = investmentRepository.getSales(holdingId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Wash-sale adjustments on held lots, by lot id (TODO 3.6), worked out again whenever this
     * holding's lots or sales change. A loss sale in another holding of the same symbol (another
     * account), or symbols being declared identical, also count; the change feed covers those, as
     * this holding's own lots and sales stay the same.
     */
    private val washAdjustments: StateFlow<Map<Long, com.financeapp.domain.reporting.HeldLotWashAdjustment>> =
        combine(_lots, sales, investmentRepository.observeChanges()) { _, _, _ -> Unit }
            .mapLatest {
                com.financeapp.domain.reporting.heldLotWashAdjustments(
                    investmentRepository.getAllSales(),
                    investmentRepository.getAllHeldLots()
                )
            }
            .catch { emit(emptyMap()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val lotAnalytics: StateFlow<List<LotAnalytics>> =
        combine(_lots, _holdingPerformance, washAdjustments) { lots, performance, wash ->
            buildLotAnalytics(lots, performance?.currentPrice, wash)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    val isRefreshing: StateFlow<Boolean> = priceRefreshService.isRefreshing

    private var chartJob: Job? = null

    init {
        // Follow lot/holding/price changes so shares, cost and gain don't go stale after a lot
        // edit (TODO 0.56). The first emission is the initial load.
        viewModelScope.launch {
            performanceRepository.observeChanges().collectLatest { loadDetails() }
        }
        loadDividends()
        observeLots()
    }

    fun loadHoldingDetails() {
        viewModelScope.launch { loadDetails() }
    }

    private suspend fun loadDetails() {
        _isLoading.value = true
        _error.value = null

        try {
            val holding = investmentRepository.getHoldingById(holdingId)
            _holding.value = holding
            _isManualPrice.value = holding != null && holding.symbol in investmentRepository.getManuallyPricedSymbols()

            // Load holding performance (null while the holding has no price)
            val performance = performanceRepository.getHoldingPerformance(holdingId)
            _holdingPerformance.value = performance

            // Load chart data for selected time range
            loadChartData()
        } catch (e: CancellationException) {
            throw e // superseded by a newer change; not an error
        } catch (e: Exception) {
            _error.value = com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't load this holding's details. Go back and open it again.")
        } finally {
            _isLoading.value = false
        }
    }

    fun selectTimeRange(timeRange: TimeRange) {
        if (_selectedTimeRange.value != timeRange) {
            _selectedTimeRange.value = timeRange
            loadChartData()
        }
    }

    /** Replaces any chart load still running, so a slow earlier range can't overwrite the latest. */
    private fun loadChartData() {
        chartJob?.cancel()
        chartJob = viewModelScope.launch {
            try {
                val data = performanceRepository.getHoldingChartData(
                    holdingId,
                    _selectedTimeRange.value
                )
                _chartData.value = data
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't load the price chart. Check your internet connection and try again.")
            }
        }
    }

    private fun loadDividends() {
        viewModelScope.launch {
            performanceRepository.getHoldingDividends(holdingId)
                .collect { dividendList ->
                    _dividends.value = dividendList
                }
        }
    }

    private fun observeLots() {
        viewModelScope.launch {
            investmentRepository.getLots(holdingId)
                .collect { _lots.value = it }
        }
    }

    fun refreshPrice() {
        viewModelScope.launch {
            val symbol = _holdingPerformance.value?.symbol ?: _holding.value?.symbol ?: return@launch

            priceRefreshService.refreshSymbol(symbol)
                .onSuccess {
                    loadHoldingDetails()
                }
                .onFailure { exception ->
                    _error.value = com.financeapp.ui.error.ErrorMessages.describe(exception, "Couldn't refresh the price. Check your internet connection and the ticker symbol, then try again.")
                }
        }
    }

    /** Lets automatic quotes price this holding's symbol again and fetches its quote now (TODO 0.44a). */
    fun useQuotesAgain() {
        viewModelScope.launch {
            val symbol = _holding.value?.symbol ?: _holdingPerformance.value?.symbol ?: return@launch
            priceRefreshService.useQuotesAgain(symbol)
                .onFailure { exception ->
                    _error.value = com.financeapp.ui.error.ErrorMessages.describe(exception, "Couldn't get a quote. Check your internet connection and the ticker symbol, then try again.")
                }
            // The cleared flag and any new price reload the details through the change feed.
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun addLot(
        date: LocalDate,
        purpose: String?,
        shares: Double,
        costBasis: Long,
        notes: String?,
        paidFromCash: Boolean = false
    ) {
        viewModelScope.launch {
            val epoch = date.toStoredMillis()
            val lot = HoldingLot(
                holdingId = holdingId,
                acquiredDate = epoch,
                purpose = purpose?.ifBlank { null },
                shares = shares,
                costBasis = costBasis,
                notes = notes?.ifBlank { null }
            )
            investmentRepository.insertHoldingLot(lot, paidFromCash)
        }
    }

    fun updateLot(
        lot: HoldingLot,
        date: LocalDate,
        purpose: String?,
        shares: Double,
        costBasis: Long,
        notes: String?
    ) {
        viewModelScope.launch {
            val updated = lot.copy(
                acquiredDate = date.toStoredMillis(),
                purpose = purpose?.ifBlank { null },
                shares = shares,
                costBasis = costBasis,
                notes = notes?.ifBlank { null },
                // Saving the editor confirms the date shown (TODO 0.44b).
                dateUnknown = false
            )
            investmentRepository.updateHoldingLot(updated)
        }
    }

    /** Marks a lot as having its basis reported to the IRS or not; later sales from it start with this (TODO 3.6). */
    fun setLotCovered(lotId: Long, covered: Boolean) {
        viewModelScope.launchReporting("change the lot") {
            investmentRepository.setLotCovered(lotId, covered)
        }
    }

    fun deleteLot(lotId: Long) {
        viewModelScope.launch {
            investmentRepository.deleteHoldingLot(lotId)
        }
    }

    /**
     * Records a sale of [shares] for [proceeds] cents on [date]: FIFO, or from [lotId] only. When
     * [depositToCash], the proceeds are credited to the account's cash (TODO 3.1).
     */
    fun sellShares(date: LocalDate, shares: Double, proceeds: Long, lotId: Long?, depositToCash: Boolean) {
        viewModelScope.launchReporting("record the sale") {
            investmentRepository.sellShares(holdingId, shares, proceeds, date.toStoredMillis(), lotId, depositToCash)
        }
    }

    /** Undoes the sale [saleId] belongs to: lots, sale record and Sell deposit together (TODO 3.5). */
    fun undoSale(saleId: Long) {
        viewModelScope.launchReporting("undo the sale") {
            investmentRepository.undoSale(saleId)
        }
    }

    fun onDispose() {
        viewModelScope.cancel()
    }
}
