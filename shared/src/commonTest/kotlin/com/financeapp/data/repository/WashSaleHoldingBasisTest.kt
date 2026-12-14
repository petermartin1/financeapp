package com.financeapp.data.repository

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.SnapshotType
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TODO 3.6 follow-up: a holding's cost and gain (Investments list, portfolio totals, Performance)
 * use its lots' basis including any wash-sale adjustment, the basis the capital-gains report will
 * charge when the shares are sold. The stored lot cost (what was paid) is left alone.
 */
class WashSaleHoldingBasisTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private lateinit var performance: PerformanceRepositoryImpl

    private class NoQuotes : QuoteRepository {
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = emptyMap()
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> =
            Result.failure(UnsupportedOperationException())
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        performance = PerformanceRepositoryImpl(database, investments, NoQuotes())
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    /** Buys 10 VTI for $1,000, sells them for $800 ($200 loss), buys 10 back for $800 within 30 days; VTI now $90. */
    private suspend fun washSale(): Long {
        val account = database.insertAccountRow()
        val first = investments.addHoldingPurchase(account, "VTI", "VTI", 10.0, 1_000_00L, LocalDate(2025, 1, 2).toStoredMillis(), null, null)
        investments.sellShares(first, 10.0, 800_00L, LocalDate(2025, 3, 1).toStoredMillis())
        val id = investments.addHoldingPurchase(account, "VTI", "VTI", 10.0, 800_00L, LocalDate(2025, 3, 10).toStoredMillis(), null, null)
        investments.updatePrice("VTI", 90_00L, System.currentTimeMillis())
        return id
    }

    @Test
    fun `the portfolio row measures the gain from the adjusted basis`() = runBlocking {
        val id = washSale()
        val row = investments.getPortfolio().first().single { it.holding.id == id }
        assertEquals(800_00L, row.holding.costBasis)       // what was paid, unchanged
        assertEquals(200_00L, row.washSaleAdjustment)
        assertEquals(1_000_00L, row.adjustedCostBasis)
        assertEquals(-100_00L, row.gainLoss)
        assertEquals(-10.0, row.gainLossPercent!!, 1e-9)
    }

    @Test
    fun `holding performance and the summary use the adjusted basis`() = runBlocking {
        val id = washSale()
        val perf = performance.getHoldingPerformance(id)!!
        assertEquals(1_000_00L, perf.costBasis)
        assertEquals(-100_00L, perf.gainLoss)
        val summary = performance.getPerformanceSummary()
        assertEquals(1_000_00L, summary.totalCostBasis)
        assertEquals(-100_00L, summary.totalGainLoss)
    }

    @Test
    fun `a new snapshot records the adjusted basis`() = runBlocking {
        washSale()
        performance.createPortfolioSnapshot(SnapshotType.DAILY)
        val cost = transaction(database) { PortfolioSnapshots.selectAll().single()[PortfolioSnapshots.totalCostBasis] }
        assertEquals(1_000_00L, cost)
    }

    @Test
    fun `a holding with no wash sale is unchanged`() = runBlocking {
        val account = database.insertAccountRow()
        val id = investments.addHoldingPurchase(account, "BND", "BND", 2.0, 150_00L, LocalDate(2025, 1, 2).toStoredMillis(), null, null)
        investments.updatePrice("BND", 100_00L, System.currentTimeMillis())
        val row = investments.getPortfolio().first().single { it.holding.id == id }
        assertEquals(0L, row.washSaleAdjustment)
        assertEquals(50_00L, row.gainLoss)
        assertEquals(150_00L, performance.getHoldingPerformance(id)!!.costBasis)
    }
}
