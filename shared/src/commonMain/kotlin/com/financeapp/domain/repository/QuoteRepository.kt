package com.financeapp.domain.repository

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote

/** A quote was not fetched because the symbol's price was set by hand (TODO 0.44a). */
class ManualPriceException(val symbol: String) : IllegalStateException(
    "$symbol has a price you entered by hand. Choose \"Use quotes again\" to get quotes for it."
)

/**
 * Repository for fetching stock quotes from external APIs
 */
interface QuoteRepository {
    /**
     * Fetch and update prices for all holdings
     * Returns map of symbol -> success/failure result
     */
    suspend fun refreshAllPrices(): Map<String, Result<StockQuote>>

    /**
     * Fetch and update price for a single symbol
     */
    suspend fun refreshPrice(symbol: String): Result<StockQuote>

    /**
     * "Use quotes again" (TODO 0.44a): stops treating [symbol]'s price as manual, then fetches and
     * stores its quote. The flag is cleared even when the fetch fails; the next refresh picks it up.
     */
    suspend fun useQuotesAgain(symbol: String): Result<StockQuote> =
        Result.failure(UnsupportedOperationException("Quotes are not supported here"))

    /**
     * Fetch historical prices for a symbol
     */
    suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>>

    /**
     * Get timestamp of last successful refresh
     */
    suspend fun getLastRefreshTime(): Long?

    /**
     * Update last refresh timestamp
     */
    suspend fun setLastRefreshTime(timestamp: Long)
}
