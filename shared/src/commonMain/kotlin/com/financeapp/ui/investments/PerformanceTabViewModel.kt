package com.financeapp.ui.investments

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.*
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

/**
 * ViewModel for the Performance tab in InvestmentScreen
 */
class PerformanceTabViewModel(
    private val performanceRepository: PerformanceRepository,
    private val priceRefreshService: PriceRefreshService
) {
    private val viewModelScope = supervisedViewModelScope()

    private val _performanceSummary = MutableStateFlow<PerformanceSummary?>(null)
    val performanceSummary: StateFlow<PerformanceSummary?> = _performanceSummary.asStateFlow()

    private val _selectedTimeRange = MutableStateFlow(TimeRange.ONE_MONTH)
    val selectedTimeRange: StateFlow<TimeRange> = _selectedTimeRange.asStateFlow()

    private val _performanceMetrics = MutableStateFlow<PerformanceMetrics?>(null)
    val performanceMetrics: StateFlow<PerformanceMetrics?> = _performanceMetrics.asStateFlow()

    private val _chartData = MutableStateFlow<PerformanceChartData?>(null)
    val chartData: StateFlow<PerformanceChartData?> = _chartData.asStateFlow()

    private val _allHoldingPerformance = MutableStateFlow<List<HoldingPerformance>>(emptyList())
    val allHoldingPerformance: StateFlow<List<HoldingPerformance>> = _allHoldingPerformance.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val isRefreshing: StateFlow<Boolean> = priceRefreshService.isRefreshing
    val lastRefreshTime: StateFlow<Long?> = priceRefreshService.lastRefreshTime
    val lastError: StateFlow<String?> = priceRefreshService.lastError

    private var timeRangeJob: Job? = null

    init {
        // The VM is a Koin single that outlives the tab, so follow holdings/lot/price changes
        // rather than loading once (TODO 0.37). The first emission is the initial load.
        viewModelScope.launch {
            performanceRepository.observeChanges().collectLatest { load() }
        }
    }

    fun loadPerformanceData() {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        _isLoading.value = true
        _error.value = null

        try {
            // Load performance summary
            val summary = performanceRepository.getPerformanceSummary()
            _performanceSummary.value = summary

            // Load all holding performances once to avoid long-lived collectors
            _allHoldingPerformance.value = performanceRepository.getAllHoldingPerformance().first()

            // Load performance metrics and chart data sequentially
            startTimeRangeLoad().join()
        } catch (e: CancellationException) {
            throw e // superseded by a newer change; not an error
        } catch (e: Exception) {
            _error.value = com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't load performance data. Try again, or pick a different date range.")
        } finally {
            _isLoading.value = false
        }
    }

    fun selectTimeRange(timeRange: TimeRange) {
        if (_selectedTimeRange.value != timeRange) {
            _selectedTimeRange.value = timeRange
            startTimeRangeLoad()
        }
    }

    /** Replaces any range load still running, so a slow earlier range can't overwrite the latest. */
    private fun startTimeRangeLoad(): Job {
        timeRangeJob?.cancel()
        return viewModelScope.launch { loadTimeRangeData() }.also { timeRangeJob = it }
    }

    /**
     * Loads both performance metrics and chart data sequentially to avoid race conditions.
     */
    private suspend fun loadTimeRangeData() {
        try {
            val metrics = performanceRepository.calculatePerformanceMetrics(_selectedTimeRange.value)
            _performanceMetrics.value = metrics

            val data = performanceRepository.getPerformanceChartData(_selectedTimeRange.value)
            _chartData.value = data
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't load data for that date range. Try a different range or try again.")
        }
    }

    fun refreshPrices() {
        viewModelScope.launch {
            priceRefreshService.refreshPrices()
            // Reload performance data after price refresh
            loadPerformanceData()
        }
    }

    fun createSnapshot() {
        viewModelScope.launch {
            try {
                performanceRepository.createPortfolioSnapshot(SnapshotType.DAILY)
                loadPerformanceData()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't save the snapshot. Try again in a moment.")
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun onDispose() {
        viewModelScope.cancel()
    }
}
