package com.financeapp.data.repository

import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.atStartOfDayIn

import kotlinx.datetime.toLocalDateTime

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.DividendEvent
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.SnapshotType
import com.financeapp.domain.model.TimeRange
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.time.Clock
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class PerformanceRepositoryTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var investmentRepository: InvestmentRepositoryImpl
    private lateinit var performanceRepository: PerformanceRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        investmentRepository = InvestmentRepositoryImpl(database, testDispatcher)
        performanceRepository = PerformanceRepositoryImpl(database, investmentRepository, FakeQuoteRepository())
    }

    @AfterTest
    fun tearDown() {
        database.clearAllTables()
    }

    @Test
    fun `createPortfolioSnapshot does not persist a zero market value for holdings without a price`() = runTest {
        val accountId = insertInvestmentAccount()
        investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "NOPRICE", name = "No Price Co", shares = 10.0, costBasis = 100_000)
        )

        performanceRepository.createPortfolioSnapshot(SnapshotType.DAILY)

        // A holding with no available price must not be recorded as $0, which would
        // permanently corrupt history with a fake -100% position.
        val snapshotRows = transaction(database) { HoldingSnapshots.selectAll().count() }
        assertEquals(0L, snapshotRows)
    }

    @Test
    fun `createPortfolioSnapshot records holdings that have a price`() = runTest {
        val accountId = insertInvestmentAccount()
        investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        investmentRepository.updatePrice("VOO", price = 200_00, date = 1_000L)

        performanceRepository.createPortfolioSnapshot(SnapshotType.DAILY)

        val marketValues = transaction(database) {
            HoldingSnapshots.selectAll().map { it[HoldingSnapshots.marketValue] }
        }
        assertEquals(1, marketValues.size)
        assertEquals(2_000_00L, marketValues.first()) // 10 shares * $200.00
    }

    // --- R11: reinvested dividends update holding shares & cost basis (DRIP) ---

    @Test
    fun `recordDividend reinvested increases holding shares and cost basis`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        investmentRepository.updatePrice("VOO", price = 50_00, date = 1_000L) // $50.00/share

        // $10.00 dividend reinvested at $50.00 buys 0.2 shares
        performanceRepository.recordDividend(
            DividendEvent(
                holdingId = holdingId, symbol = "VOO", paymentDate = 2_000L,
                amount = 10_00, perShare = 100, shares = 10.0, isReinvested = true
            )
        )

        val updated = investmentRepository.getHoldingById(holdingId)!!
        assertEquals(10.2, updated.shares, 0.0001)
        assertEquals(101_000L, updated.costBasis) // original $1000 + reinvested $10
    }

    @Test
    fun `recordDividend cash payout leaves holding shares and cost basis unchanged`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        investmentRepository.updatePrice("VOO", price = 50_00, date = 1_000L)

        performanceRepository.recordDividend(
            DividendEvent(
                holdingId = holdingId, symbol = "VOO", paymentDate = 2_000L,
                amount = 10_00, perShare = 100, shares = 10.0, isReinvested = false
            )
        )

        val updated = investmentRepository.getHoldingById(holdingId)!!
        assertEquals(10.0, updated.shares, 0.0001)
        assertEquals(100_000L, updated.costBasis)
    }

    @Test
    fun `recordDividend reinvested with no known price records event without corrupting holding`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        // No price recorded for VOO

        performanceRepository.recordDividend(
            DividendEvent(
                holdingId = holdingId, symbol = "VOO", paymentDate = 2_000L,
                amount = 10_00, perShare = 100, shares = 10.0, isReinvested = true
            )
        )

        // Without a price we cannot determine reinvested shares, so the holding must be
        // left untouched rather than fabricating a share count.
        val updated = investmentRepository.getHoldingById(holdingId)!!
        assertEquals(10.0, updated.shares, 0.0001)
        assertEquals(100_000L, updated.costBasis)
        val events = performanceRepository.getHoldingDividends(holdingId).first()
        assertEquals(1, events.size)
    }

    @Test
    fun `recordDividend reinvested keeps lot totals consistent with the holding`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        // Materialize the position as a lot so lots become the source of truth.
        investmentRepository.insertHoldingLot(
            HoldingLot(holdingId = holdingId, acquiredDate = 500L, purpose = null, shares = 10.0, costBasis = 100_000)
        )
        investmentRepository.updatePrice("VOO", price = 50_00, date = 1_000L)

        performanceRepository.recordDividend(
            DividendEvent(
                holdingId = holdingId, symbol = "VOO", paymentDate = 2_000L,
                amount = 10_00, perShare = 100, shares = 10.0, isReinvested = true
            )
        )

        val updated = investmentRepository.getHoldingById(holdingId)!!
        assertEquals(10.2, updated.shares, 0.0001)
        assertEquals(101_000L, updated.costBasis)

        // Lots must still sum to the holding totals, or a later recalculation would
        // silently drop the reinvested shares.
        val lots = investmentRepository.getLots(holdingId).first()
        assertEquals(10.2, lots.sumOf { it.shares }, 0.0001)
        assertEquals(101_000L, lots.sumOf { it.costBasis })
    }

    // --- R12: holding chart gain base is cost basis, not the previous snapshot ---

    @Test
    fun `getHoldingChartData measures gain against cost basis, not the previous snapshot`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        // Both snapshots are already above cost basis, so "previous value" != cost basis.
        insertHoldingSnapshot(holdingId, date = 1_000L, marketValue = 120_000, costBasis = 100_000, price = 120_00)
        insertHoldingSnapshot(holdingId, date = 2_000L, marketValue = 130_000, costBasis = 100_000, price = 130_00)

        val chart = performanceRepository.getHoldingChartData(holdingId, TimeRange.ALL_TIME)

        assertEquals(2, chart.dataPoints.size)
        assertEquals(20_000L, chart.dataPoints[0].gainLoss) // 120,000 - 100,000
        assertEquals(30_000L, chart.dataPoints[1].gainLoss) // 130,000 - 100,000 (not 130k - 120k)
        assertEquals(30.0, chart.dataPoints[1].gainLossPercent, 0.0001)
    }

    // --- Residual `?: 0L`: unpriced holdings must not distort the performance tab ---

    @Test
    fun `getAllHoldingPerformance excludes holdings without a known price`() = runTest {
        val accountId = insertInvestmentAccount()
        investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        investmentRepository.updatePrice("VOO", price = 120_00, date = 1_000L)
        investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "NOPRICE", name = "No Price Co", shares = 5.0, costBasis = 50_000)
        )

        val perfs = performanceRepository.getAllHoldingPerformance().first()

        // The unpriced holding would otherwise show a fake -100% loss and skew allocation.
        assertEquals(1, perfs.size)
        assertEquals("VOO", perfs[0].symbol)
        assertEquals(100.0, perfs[0].allocation, 0.0001)
    }

    @Test
    fun `getHoldingPerformance returns null for a holding without a known price`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "NOPRICE", name = "No Price Co", shares = 5.0, costBasis = 50_000)
        )

        assertNull(performanceRepository.getHoldingPerformance(holdingId))
    }

    @Test
    fun `getPerformanceSummary excludes unpriced holdings from totals`() = runTest {
        val accountId = insertInvestmentAccount()
        investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = "S&P 500", shares = 10.0, costBasis = 100_000)
        )
        investmentRepository.updatePrice("VOO", price = 120_00, date = 1_000L)
        investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "NOPRICE", name = "No Price Co", shares = 5.0, costBasis = 50_000)
        )

        val summary = performanceRepository.getPerformanceSummary()

        assertEquals(120_000L, summary.totalValue)
        assertEquals(100_000L, summary.totalCostBasis) // excludes the unpriced holding's cost basis
    }

    private fun insertHoldingSnapshot(
        holdingId: Long,
        date: Long,
        marketValue: Long,
        costBasis: Long,
        price: Long,
        shares: Double = 10.0
    ) = transaction(database) {
        val snapshotId = PortfolioSnapshots.insertAndGetId {
            it[PortfolioSnapshots.date] = date
            it[snapshotType] = SnapshotType.DAILY.name
            it[totalValue] = marketValue
            it[totalCostBasis] = costBasis
            it[totalGainLoss] = marketValue - costBasis
        }
        HoldingSnapshots.insert {
            it[portfolioSnapshotId] = snapshotId
            it[HoldingSnapshots.holdingId] = holdingId.toInt()
            it[symbol] = "VOO"
            it[HoldingSnapshots.shares] = shares
            it[HoldingSnapshots.costBasis] = costBasis
            it[HoldingSnapshots.marketValue] = marketValue
            it[HoldingSnapshots.price] = price
        }
        Unit
    }

    private fun insertSnapshot(dateMs: Long, value: Long, costBasis: Long) = transaction(database) {
        PortfolioSnapshots.insert {
            it[date] = dateMs
            it[totalValue] = value
            it[totalCostBasis] = costBasis
            it[totalGainLoss] = value - costBasis
            it[snapshotType] = "DAILY"
        }
    }

    private val dayMs = 24L * 60 * 60 * 1000

    @Test
    fun `performance return excludes new contributions`() = runTest {
        val now = Clock.System.now().toEpochMilliseconds()
        // Day 0: $1,000 invested. Day 1: another $1,000 bought, and the market adds $100.
        insertSnapshot(now - 10 * dayMs, value = 100_000, costBasis = 100_000)
        insertSnapshot(now - 9 * dayMs, value = 210_000, costBasis = 200_000)

        val metrics = requireNotNull(performanceRepository.calculatePerformanceMetrics(TimeRange.ONE_MONTH))

        assertEquals(10_000L, metrics.totalReturn, "only market movement, not the $1,000 deposit")
        assertEquals(10.0, metrics.totalReturnPercent, 1e-9)
        // Under a year, the period return is shown rather than extrapolated to a yearly rate.
        assertEquals(10.0, metrics.timeWeightedReturn, 1e-9)
    }

    @Test
    fun `day change compares against the last price from a previous day`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = null, shares = 10.0, costBasis = 100_000)
        )
        val tz = kotlinx.datetime.TimeZone.currentSystemDefault()
        val startOfToday = Clock.System.now().toLocalDateTime(tz).date.atStartOfDayIn(tz).toEpochMilliseconds()
        investmentRepository.updatePrice("VOO", price = 100_00, date = startOfToday - 12 * 60 * 60 * 1000)
        investmentRepository.updatePrice("VOO", price = 101_00, date = startOfToday + 60_000)
        investmentRepository.updatePrice("VOO", price = 102_00, date = startOfToday + 120_000)

        val perf = requireNotNull(performanceRepository.getHoldingPerformance(holdingId))

        assertEquals(102_00L, perf.currentPrice)
        assertEquals(10 * 2_00L, perf.dayChange, "vs yesterday's close, not the previous intraday refresh")
    }

    @Test
    fun `day change uses the quote's previous close, not a week-old stored price (TODO 0_23)`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = null, shares = 10.0, costBasis = 100_000)
        )
        val now = Clock.System.now().toEpochMilliseconds()
        investmentRepository.updatePrice("VOO", price = 90_00, date = now - 7 * DAY_MS)
        investmentRepository.updatePrice("VOO", price = 102_00, date = now, previousClose = 101_00)

        val perf = requireNotNull(performanceRepository.getHoldingPerformance(holdingId))

        assertEquals(10 * 1_00L, perf.dayChange, "vs Yahoo's previous close, not last week's stored price")
        assertEquals(100.0 / 101.0, perf.dayChangePercent, 1e-9)
    }

    @Test
    fun `day change uses the previous close even when the prior row is an intraday price (TODO 0_23)`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = null, shares = 10.0, costBasis = 100_000)
        )
        val now = Clock.System.now().toEpochMilliseconds()
        // Yesterday's row is a mid-session price (app closed before the close).
        investmentRepository.updatePrice("VOO", price = 98_00, date = now - DAY_MS, previousClose = 97_00)
        investmentRepository.updatePrice("VOO", price = 102_00, date = now, previousClose = 100_00)

        val perf = requireNotNull(performanceRepository.getHoldingPerformance(holdingId))

        assertEquals(10 * 2_00L, perf.dayChange)
    }

    @Test
    fun `a manual price entry later the same day keeps the refreshed previous close (TODO 0_23)`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = null, shares = 10.0, costBasis = 100_000)
        )
        val tz = kotlinx.datetime.TimeZone.currentSystemDefault()
        val startOfToday = Clock.System.now().toLocalDateTime(tz).date.atStartOfDayIn(tz).toEpochMilliseconds()
        investmentRepository.updatePrice("VOO", price = 102_00, date = startOfToday + 60_000, previousClose = 100_00)
        investmentRepository.updatePrice("VOO", price = 103_00, date = startOfToday + 120_000)

        val perf = requireNotNull(performanceRepository.getHoldingPerformance(holdingId))

        assertEquals(100_00L, investmentRepository.getLatestPrice("VOO")!!.previousClose)
        assertEquals(10 * 3_00L, perf.dayChange)
    }

    @Test
    fun `without a previous close a week-old stored price is not reported as today's change (TODO 0_23)`() = runTest {
        val accountId = insertInvestmentAccount()
        val holdingId = investmentRepository.insertHolding(
            Holding(accountId = accountId, symbol = "VOO", name = null, shares = 10.0, costBasis = 100_000)
        )
        val now = Clock.System.now().toEpochMilliseconds()
        investmentRepository.updatePrice("VOO", price = 90_00, date = now - 7 * DAY_MS)
        investmentRepository.updatePrice("VOO", price = 102_00, date = now)

        val perf = requireNotNull(performanceRepository.getHoldingPerformance(holdingId))

        assertEquals(0L, perf.dayChange)
        assertEquals(0.0, perf.dayChangePercent, 0.0)
    }

    @Test
    fun `repeated price refreshes on one day keep a single row per day`() = runTest {
        val tz = kotlinx.datetime.TimeZone.currentSystemDefault()
        val startOfToday = Clock.System.now().toLocalDateTime(tz).date.atStartOfDayIn(tz).toEpochMilliseconds()
        repeat(4) { i -> investmentRepository.updatePrice("VOO", price = 100_00L + i, date = startOfToday + i * 15 * 60_000L) }

        val history = investmentRepository.getPriceHistory("VOO", 10)

        assertEquals(1, history.size)
        assertEquals(100_03L, history.single().price)
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }

    private fun insertInvestmentAccount(): Long = transaction(database) {
        val now = Clock.System.now().toEpochMilliseconds()
        Accounts.insertAndGetId {
            it[name] = "Brokerage"
            it[type] = AccountType.INVESTMENT.name
            it[institution] = "Test"
            it[accountNumber] = "****1234"
            it[currency] = "USD"
            it[isActive] = true
            it[createdAt] = now
            it[updatedAt] = now
        }.value.toLong()
    }

    /**
     * createPortfolioSnapshot only depends on InvestmentRepository; quotes are not used,
     * so this fake satisfies the constructor without any network setup.
     */
    private class FakeQuoteRepository : QuoteRepository {
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = emptyMap()
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> =
            Result.failure(UnsupportedOperationException("not used in test"))
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> =
            Result.failure(UnsupportedOperationException("not used in test"))
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    // --- Sales leave at what they fetched, not at cost ---

    private fun storedDay(y: Int, m: Int, d: Int) = kotlinx.datetime.LocalDate(y, m, d).toStoredMillis()

    /** A snapshot now; waits a moment so two in a row never share a timestamp. */
    private suspend fun snapshotNow() {
        Thread.sleep(5)
        performanceRepository.createPortfolioSnapshot(SnapshotType.DAILY)
        Thread.sleep(5)
    }

    private suspend fun metrics() = requireNotNull(performanceRepository.calculatePerformanceMetrics(TimeRange.ONE_MONTH))

    @Test
    fun `selling shares that have gone up is not a loss`() = runTest {
        val id = investmentRepository.addHoldingPurchase(insertInvestmentAccount(), "VTI", null, 1.0, 100_00L, storedDay(2024, 1, 2), null, null)
        investmentRepository.updatePrice("VTI", 200_00L, Clock.System.now().toEpochMilliseconds())
        snapshotNow()
        investmentRepository.sellShares(id, 1.0, 200_00L, storedDay(2026, 1, 2))
        snapshotNow()

        val m = metrics()
        assertEquals(0L, m.totalReturn)
        assertEquals(0.0, m.totalReturnPercent, 1e-9)
        assertEquals(0.0, m.timeWeightedReturn, 1e-9)
        assertEquals(0.0, m.volatility, 1e-9)
    }

    @Test
    fun `a sale counts at its proceeds, even when shares are bought back before the next snapshot`() = runTest {
        val account = insertInvestmentAccount()
        val id = investmentRepository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00L, storedDay(2024, 1, 2), null, null)
        investmentRepository.updatePrice("VTI", 200_00L, Clock.System.now().toEpochMilliseconds())
        snapshotNow()
        // Sold for $10 a share less than the snapshot price, then bought back at the snapshot price.
        investmentRepository.sellShares(id, 10.0, 1_900_00L, storedDay(2026, 1, 2))
        investmentRepository.addHoldingPurchase(account, "VTI", null, 10.0, 2_000_00L, storedDay(2026, 1, 3), null, null)
        snapshotNow()

        assertEquals(-100_00L, metrics().totalReturn)
    }

    @Test
    fun `selling at a loss and buying straight back is no market movement, wash sale or not`() = runTest {
        val account = insertInvestmentAccount()
        val id = investmentRepository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00L, storedDay(2024, 1, 2), null, null)
        investmentRepository.updatePrice("VTI", 80_00L, Clock.System.now().toEpochMilliseconds())
        snapshotNow()
        investmentRepository.sellShares(id, 10.0, 800_00L, storedDay(2026, 1, 2))
        investmentRepository.addHoldingPurchase(account, "VTI", null, 10.0, 800_00L, storedDay(2026, 1, 3), null, null)
        snapshotNow()

        assertEquals(0L, metrics().totalReturn)
    }

    @Test
    fun `shares gone with no sale recorded since the snapshot leave at the current price`() = runTest {
        val now = Clock.System.now().toEpochMilliseconds()
        val id = investmentRepository.insertHolding(
            Holding(accountId = insertInvestmentAccount(), symbol = "VOO", name = null, shares = 4.0, costBasis = 400_00)
        )
        insertHoldingSnapshot(id, now - 3 * dayMs, marketValue = 2_000_00, costBasis = 1_000_00, price = 200_00, shares = 10.0)
        insertHoldingSnapshot(id, now - 2 * dayMs, marketValue = 840_00, costBasis = 400_00, price = 210_00, shares = 4.0)

        assertEquals(100_00L, metrics().totalReturn, "10 shares each up $10")
    }

    @Test
    fun `a split between snapshots is no gain or loss`() = runTest {
        val now = Clock.System.now().toEpochMilliseconds()
        val id = investmentRepository.insertHolding(
            Holding(accountId = insertInvestmentAccount(), symbol = "VOO", name = null, shares = 20.0, costBasis = 1_000_00)
        )
        insertHoldingSnapshot(id, now - 4 * dayMs, marketValue = 2_000_00, costBasis = 1_000_00, price = 200_00, shares = 10.0)
        insertHoldingSnapshot(id, now - 3 * dayMs, marketValue = 2_000_00, costBasis = 1_000_00, price = 100_00, shares = 20.0)
        insertHoldingSnapshot(id, now - 2 * dayMs, marketValue = 2_000_00, costBasis = 1_000_00, price = 400_00, shares = 5.0)

        assertEquals(0L, metrics().totalReturn)
    }

    @Test
    fun `older snapshots without holding rows don't show a full sale as a loss`() = runTest {
        val now = Clock.System.now().toEpochMilliseconds()
        insertSnapshot(now - 3 * dayMs, value = 200_00, costBasis = 100_00)
        insertSnapshot(now - 2 * dayMs, value = 0, costBasis = 0)

        assertEquals(0L, metrics().totalReturn)
    }

    @Test
    fun `a fully sold holding is never the best or worst performer`() = runTest {
        val account = insertInvestmentAccount()
        val now = Clock.System.now().toEpochMilliseconds()
        investmentRepository.addHoldingPurchase(account, "DOWN", null, 1.0, 100_00L, storedDay(2024, 1, 2), null, null)
        val sold = investmentRepository.addHoldingPurchase(account, "SOLD", null, 1.0, 100_00L, storedDay(2024, 1, 2), null, null)
        investmentRepository.updatePrice("DOWN", 90_00L, now)
        investmentRepository.updatePrice("SOLD", 100_00L, now)
        investmentRepository.sellShares(sold, 1.0, 100_00L, storedDay(2026, 1, 2))

        val summary = performanceRepository.getPerformanceSummary()
        assertEquals("DOWN", summary.bestPerformer?.symbol)
        assertEquals(listOf("DOWN"), summary.topHoldings.map { it.symbol })
        assertEquals(listOf("DOWN"), performanceRepository.getAllHoldingPerformance().first().map { it.symbol })
    }
}
