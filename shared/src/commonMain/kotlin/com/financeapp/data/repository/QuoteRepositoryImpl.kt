package com.financeapp.data.repository

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.data.quotes.YahooFinanceClient
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.ManualPriceException
import com.financeapp.domain.repository.QuoteRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * Implementation of QuoteRepository using Yahoo Finance API
 */
class QuoteRepositoryImpl(
    private val yahooFinanceClient: YahooFinanceClient,
    private val investmentRepository: InvestmentRepository,
    private val preferencesStore: PreferencesStore
) : QuoteRepository {

    companion object {
        private const val PREF_KEY_LAST_REFRESH = "last_quote_refresh"
    }

    override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = withContext(Dispatchers.IO) {
        // Get all unique symbols from holdings and open short sales, leaving out those priced by hand (TODO 0.44a)
        val holdings = investmentRepository.getAllHoldings()
        val shorts = investmentRepository.getShortPositions().first()
        val manual = investmentRepository.getManuallyPricedSymbols()
        val symbols = (holdings.map { it.symbol } + shorts.map { it.symbol }).distinct().filterNot { it in manual }

        if (symbols.isEmpty()) {
            return@withContext emptyMap()
        }

        // Fetch quotes
        val quotes = yahooFinanceClient.getQuotes(symbols)

        // Update database for successful fetches. A symbol priced by hand while its quote was in
        // flight is not overwritten, and drops out of the results: it was skipped, not updated.
        val now = Clock.System.now().toEpochMilliseconds()
        val skipped = mutableSetOf<String>()
        quotes.forEach { (symbol, result) ->
            result.onSuccess { quote ->
                if (!investmentRepository.updateQuotedPrice(symbol, quote.price, now, quote.previousClose)) skipped += symbol
            }
        }
        val results = quotes - skipped

        // Update last refresh time if at least one succeeded
        if (results.values.any { it.isSuccess }) {
            setLastRefreshTime(now)
        }

        results
    }

    override suspend fun refreshPrice(symbol: String): Result<StockQuote> = withContext(Dispatchers.IO) {
        if (symbol in investmentRepository.getManuallyPricedSymbols()) {
            return@withContext Result.failure(ManualPriceException(symbol))
        }
        val result = yahooFinanceClient.getQuote(symbol)

        result.fold(
            onSuccess = { quote ->
                val now = Clock.System.now().toEpochMilliseconds()
                if (investmentRepository.updateQuotedPrice(symbol, quote.price, now, quote.previousClose)) result
                else Result.failure(ManualPriceException(symbol)) // priced by hand while in flight
            },
            onFailure = { result }
        )
    }

    override suspend fun useQuotesAgain(symbol: String): Result<StockQuote> = withContext(Dispatchers.IO) {
        investmentRepository.clearManualPrice(symbol)
        refreshPrice(symbol)
    }

    override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> =
        withContext(Dispatchers.IO) {
            yahooFinanceClient.getPriceHistory(symbol, days)
        }

    override suspend fun getLastRefreshTime(): Long? = withContext(Dispatchers.IO) {
        preferencesStore.getString(PREF_KEY_LAST_REFRESH)?.toLongOrNull()
    }

    override suspend fun setLastRefreshTime(timestamp: Long) = withContext(Dispatchers.IO) {
        preferencesStore.putString(PREF_KEY_LAST_REFRESH, timestamp.toString())
    }
}
