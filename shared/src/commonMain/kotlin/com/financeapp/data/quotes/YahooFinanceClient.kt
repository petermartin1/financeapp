package com.financeapp.data.quotes

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Clock

/**
 * Yahoo Finance API client for stock quotes
 * Uses Yahoo Finance v8 API (free, no API key required)
 */
class YahooFinanceClient(
    private val httpClient: HttpClient
) {
    companion object {
        internal const val BASE_URL = "https://query1.finance.yahoo.com/v8/finance/chart"
        private const val REQUEST_TIMEOUT_MS = 10000L
        /** The only currency the app keeps. Yahoo's "GBp" (pence) and the like are refused with the rest. */
        private const val USD = "USD"
        private const val MAX_SYMBOLS_PER_REQUEST = 10
    }

    /**
     * Fetch current quote for a single symbol
     */
    suspend fun getQuote(symbol: String): Result<StockQuote> {
        return try {
            val response = httpClient.get(yahooChartUrl(symbol)) {
                parameter("interval", "1d")
                parameter("range", "1d")
            }

            if (response.status == HttpStatusCode.OK) {
                val yahooResponse: YahooChartResponse = response.body()
                val result = yahooResponse.chart.result.firstOrNull()
                    ?: return Result.failure(Exception("No data for symbol: $symbol"))

                val meta = result.meta
                if (meta.currency != USD) return Result.failure(ForeignCurrencyQuoteException(symbol, meta.currency))
                val quote = StockQuote(
                    symbol = symbol,
                    price = meta.regularMarketPrice.toCents(),
                    timestamp = Clock.System.now().toEpochMilliseconds(),
                    currency = meta.currency,
                    // The prior session's close: what "today's change" is measured against.
                    previousClose = (meta.previousClose ?: meta.chartPreviousClose)?.toCents()
                )
                Result.success(quote)
            } else {
                Result.failure(Exception("HTTP ${response.status.value}: Failed to fetch $symbol"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(Exception("Couldn't get a quote for $symbol. Check your internet connection and the ticker symbol, then try again.", e))
        }
    }

    /**
     * Batch fetch quotes for multiple symbols
     * Splits into batches if needed to avoid rate limits
     */
    suspend fun getQuotes(symbols: List<String>): Map<String, Result<StockQuote>> {
        val results = mutableMapOf<String, Result<StockQuote>>()

        symbols.chunked(MAX_SYMBOLS_PER_REQUEST).forEach { batch ->
            batch.forEach { symbol ->
                results[symbol] = getQuote(symbol)
            }
            // Small delay between batches to avoid rate limiting
            kotlinx.coroutines.delay(100)
        }

        return results
    }

    /**
     * Fetch historical prices for a symbol
     */
    suspend fun getPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> {
        return try {
            val response = httpClient.get(yahooChartUrl(symbol)) {
                parameter("interval", "1d")
                parameter("range", "${days}d")
            }

            if (response.status == HttpStatusCode.OK) {
                val yahooResponse: YahooChartResponse = response.body()
                val result = yahooResponse.chart.result.firstOrNull()
                    ?: return Result.failure(Exception("No data for symbol: $symbol"))

                if (result.meta.currency != USD) {
                    return Result.failure(ForeignCurrencyQuoteException(symbol, result.meta.currency))
                }

                val timestamps = result.timestamp ?: emptyList()
                val quotes = result.indicators?.quote?.firstOrNull()
                val closes = quotes?.close ?: emptyList()

                val history = timestamps.zip(closes).mapNotNull { (timestamp, close) ->
                    close?.let {
                        HistoricalPrice(
                            symbol = symbol,
                            date = timestamp * 1000, // Convert to milliseconds
                            price = it.toCents()
                        )
                    }
                }

                Result.success(history)
            } else {
                Result.failure(Exception("HTTP ${response.status.value}: Failed to fetch history for $symbol"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(Exception("Couldn't get price history for $symbol. Check your internet connection and the ticker symbol, then try again.", e))
        }
    }
}

/** Yahoo's price isn't in US dollars, the only currency the app keeps, so it can't be used as one. */
class ForeignCurrencyQuoteException(symbol: String, currency: String) : IllegalStateException(
    "$symbol is quoted in $currency, not US dollars. Use \"Update Price\" to enter its price in dollars by hand."
)

/** Dollars to cents, rounded half up on the decimal digits Yahoo sent. */
private fun Double.toCents(): Long =
    java.math.BigDecimal.valueOf(this).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).toLong()

/**
 * Builds the Yahoo chart URL for a symbol, percent-encoding the symbol as a single path segment
 * so a malformed/hostile ticker (containing '/', '?', '#', spaces, etc.) cannot alter the request
 * path or append query parameters.
 */
internal fun yahooChartUrl(symbol: String): String =
    "${YahooFinanceClient.BASE_URL}/${symbol.encodeURLPathPart()}"

/**
 * Current stock quote data
 */
data class StockQuote(
    val symbol: String,
    val price: Long, // in cents
    val timestamp: Long,
    val currency: String = "USD",
    val previousClose: Long? = null // in cents; null when Yahoo didn't report one
)

/**
 * Historical price data point
 */
data class HistoricalPrice(
    val symbol: String,
    val date: Long, // timestamp in milliseconds
    val price: Long  // in cents
)

// Yahoo Finance API response models
@Serializable
private data class YahooChartResponse(
    val chart: YahooChart
)

@Serializable
private data class YahooChart(
    val result: List<YahooChartResult>
)

@Serializable
private data class YahooChartResult(
    val meta: YahooMeta,
    val timestamp: List<Long>? = null,
    val indicators: YahooIndicators? = null
)

@Serializable
private data class YahooMeta(
    @SerialName("regularMarketPrice")
    val regularMarketPrice: Double,
    val currency: String,
    val previousClose: Double? = null,
    val chartPreviousClose: Double? = null
)

@Serializable
private data class YahooIndicators(
    val quote: List<YahooQuote>? = null
)

@Serializable
private data class YahooQuote(
    val close: List<Double?>? = null
)
