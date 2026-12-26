package com.financeapp.domain.service

import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.QuoteRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/**
 * Service for automatically refreshing stock prices
 */
class PriceRefreshService(
    private val quoteRepository: QuoteRepository,
    private val investmentRepository: InvestmentRepository,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    private var refreshJob: Job? = null
    private val refreshMutex = Mutex()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastRefreshTime = MutableStateFlow<Long?>(null)
    val lastRefreshTime: StateFlow<Long?> = _lastRefreshTime.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /**
     * Start automatic price refresh with the specified interval
     * @param intervalMinutes Refresh interval in minutes (default: 15 minutes)
     */
    fun startAutoRefresh(intervalMinutes: Int = 15) {
        stopAutoRefresh()

        refreshJob = scope.launch {
            while (isActive) {
                refreshPrices()
                delay(intervalMinutes * 60 * 1000L) // Convert to milliseconds
            }
        }
    }

    /**
     * Stop automatic price refresh
     */
    fun stopAutoRefresh() {
        refreshJob?.cancel()
        refreshJob = null
    }

    /**
     * Manually trigger a price refresh
     */
    suspend fun refreshPrices(): RefreshResult {
        // Use tryLock to return immediately if already refreshing
        if (!refreshMutex.tryLock()) {
            return RefreshResult.AlreadyInProgress
        }

        return try {
            _isRefreshing.value = true
            _lastError.value = null

            val results = quoteRepository.refreshAllPrices()

            val successCount = results.values.count { it.isSuccess }
            val failureCount = results.values.count { it.isFailure }

            if (failureCount > 0) {
                val errorMessages = results.filter { it.value.isFailure }
                    .map { "${it.key}: ${com.financeapp.ui.error.ErrorMessages.describe(it.value.exceptionOrNull(), "price unavailable")}" }
                    .take(3) // Only keep first 3 errors
                    .joinToString(", ")
                _lastError.value = errorMessages
            }

            // A refresh where every quote failed is not "prices updated" (TODO 0.41). With no
            // symbols at all nothing is stale, so that still counts as an up-to-date refresh.
            if (successCount > 0 || failureCount == 0) {
                val now = clock()
                _lastRefreshTime.value = now
                quoteRepository.setLastRefreshTime(now)
            }

            RefreshResult.Success(successCount, failureCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _lastError.value = com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't refresh prices. Check your internet connection and try again.")
            RefreshResult.Failure(e)
        } finally {
            _isRefreshing.value = false
            refreshMutex.unlock()
        }
    }

    /**
     * Refresh price for a single symbol
     */
    suspend fun refreshSymbol(symbol: String): Result<Unit> {
        return try {
            val result = quoteRepository.refreshPrice(symbol)
            result.map { }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** "Use quotes again" on [symbol] (TODO 0.44a): see [QuoteRepository.useQuotesAgain]. */
    suspend fun useQuotesAgain(symbol: String): Result<Unit> = try {
        quoteRepository.useQuotesAgain(symbol).map { }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * Get time since last refresh in minutes
     */
    suspend fun getMinutesSinceLastRefresh(): Long? {
        val lastRefresh = quoteRepository.getLastRefreshTime() ?: return null
        val now = clock()
        return (now - lastRefresh) / (60 * 1000L)
    }

    /**
     * Check if prices need refreshing based on age
     * @param maxAgeMinutes Maximum age in minutes before refresh is needed
     */
    suspend fun needsRefresh(maxAgeMinutes: Int = 15): Boolean {
        val minutesSinceRefresh = getMinutesSinceLastRefresh() ?: return true
        return minutesSinceRefresh >= maxAgeMinutes
    }

    /**
     * Clean up resources
     */
    /** True once [shutdown] has stopped this service for good. */
    val isShutDown: Boolean get() = !scope.isActive

    fun shutdown() {
        stopAutoRefresh()
        scope.cancel()
    }
}

/**
 * Result of a price refresh operation
 */
sealed class RefreshResult {
    /**
     * Refresh completed successfully
     * @param successCount Number of symbols successfully refreshed
     * @param failureCount Number of symbols that failed to refresh
     */
    data class Success(val successCount: Int, val failureCount: Int) : RefreshResult()

    /**
     * Refresh failed with an exception
     */
    data class Failure(val exception: Exception) : RefreshResult()

    /**
     * Refresh already in progress
     */
    data object AlreadyInProgress : RefreshResult()
}
