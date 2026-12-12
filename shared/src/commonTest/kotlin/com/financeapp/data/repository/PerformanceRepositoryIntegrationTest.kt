package com.financeapp.data.repository

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.DividendEvent
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.SnapshotType
import com.financeapp.domain.model.TimeRange
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * PerformanceRepositoryImpl against a real H2 database. The repository reads the system clock,
 * so snapshot dates are placed relative to "now" with whole-day offsets.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PerformanceRepositoryIntegrationTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private lateinit var performance: PerformanceRepositoryImpl
    private val day = 86_400_000L
    private val now get() = System.currentTimeMillis()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        performance = PerformanceRepositoryImpl(database, investments, NoQuotes)
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private object NoQuotes : QuoteRepository {
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = emptyMap()
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> = Result.success(emptyList())
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    private fun snapshot(date: Long, value: Long, cost: Long, type: String = "DAILY"): Long = transaction(database) {
        PortfolioSnapshots.insertAndGetId {
            it[PortfolioSnapshots.date] = date
            it[totalValue] = value
            it[totalCostBasis] = cost
            it[totalGainLoss] = value - cost
            it[snapshotType] = type
        }.value.toLong()
    }

    private fun holdingSnapshot(portfolioSnapshotId: Long, holdingId: Long?, value: Long, cost: Long, shares: Double = 1.0, price: Long = value) =
        transaction(database) {
            HoldingSnapshots.insert {
                it[HoldingSnapshots.portfolioSnapshotId] = portfolioSnapshotId.toInt()
                it[HoldingSnapshots.holdingId] = holdingId?.toInt()
                it[symbol] = "X"
                it[HoldingSnapshots.shares] = shares
                it[costBasis] = cost
                it[marketValue] = value
                it[HoldingSnapshots.price] = price
            }
        }

    private suspend fun holding(symbol: String, shares: Double, cost: Long, name: String? = null) =
        investments.insertHolding(Holding(accountId = database.insertAccountRow(), symbol = symbol, name = name, shares = shares, costBasis = cost))

    // --- snapshot queries ---

    @Test
    fun `portfolio snapshots in a range include both ends and come oldest first`() = runTest {
        snapshot(5_000L, 3, 0)
        snapshot(1_000L, 1, 0)
        snapshot(3_000L, 2, 0)
        snapshot(999L, 9, 0)
        snapshot(5_001L, 9, 0)

        val snapshots = performance.getPortfolioSnapshots(1_000L, 5_000L).first()

        assertEquals(listOf(1_000L, 3_000L, 5_000L), snapshots.map { it.date })
        assertEquals(listOf(1L, 2L, 3L), snapshots.map { it.totalValue })
    }

    @Test
    fun `the latest portfolio snapshot is the one with the newest date`() = runTest {
        snapshot(3_000L, 30, 0)
        snapshot(9_000L, 90, 10, type = "WEEKLY")
        snapshot(5_000L, 50, 0)

        val latest = performance.getLatestPortfolioSnapshot()!!

        assertEquals(9_000L, latest.date)
        assertEquals(80L, latest.totalGainLoss)
        assertEquals(SnapshotType.WEEKLY, latest.snapshotType)
    }

    @Test
    fun `no snapshots means no latest snapshot`() = runTest {
        assertNull(performance.getLatestPortfolioSnapshot())
    }

    @Test
    fun `createHoldingSnapshots records a portfolio snapshot of priced holdings`() = runTest {
        holding("VTI", shares = 3.0, cost = 600_00L)
        investments.updatePrice("VTI", 250_00L, now)

        performance.createHoldingSnapshots(SnapshotType.WEEKLY)

        val latest = performance.getLatestPortfolioSnapshot()!!
        assertEquals(750_00L, latest.totalValue)
        assertEquals(600_00L, latest.totalCostBasis)
        assertEquals(150_00L, latest.totalGainLoss)
        assertEquals(SnapshotType.WEEKLY, latest.snapshotType)
    }

    @Test
    fun `a snapshot rounds fractional-share market value to the nearest cent`() = runTest {
        holding("VTI", shares = 0.333, cost = 100L)
        investments.updatePrice("VTI", 10_01L, now) // 0.333 * 1001 = 333.333 cents

        performance.createPortfolioSnapshot(SnapshotType.DAILY)

        assertEquals(333L, performance.getLatestPortfolioSnapshot()!!.totalValue)
    }

    @Test
    fun `holding snapshots for one holding are filtered by holding and date, gain against cost`() = runTest {
        val vti = holding("VTI", 1.0, 1L)
        val bnd = holding("BND", 1.0, 1L)
        val s1 = snapshot(1_000L, 0, 0)
        val s2 = snapshot(2_000L, 0, 0)
        val s3 = snapshot(3_000L, 0, 0)
        holdingSnapshot(s2, vti, value = 900_00L, cost = 1_000_00L, shares = 4.0, price = 225_00L)
        holdingSnapshot(s1, vti, value = 1_100_00L, cost = 1_000_00L)
        holdingSnapshot(s3, vti, value = 5L, cost = 5L) // outside the range
        holdingSnapshot(s2, bnd, value = 7L, cost = 7L)

        val rows = performance.getHoldingSnapshots(vti, 1_000L, 2_000L).first()

        assertEquals(listOf(1_000L, 2_000L), rows.map { it.date })
        assertEquals(listOf(100_00L, -100_00L), rows.map { it.gainLoss })
        assertEquals(4.0, rows[1].quantity, 0.0)
        assertEquals(225_00L, rows[1].price)
        assertEquals(vti, rows[1].holdingId)
    }

    @Test
    fun `holding snapshots for a date list every holding on that date`() = runTest {
        val vti = holding("VTI", 1.0, 1L)
        val s1 = snapshot(1_000L, 0, 0)
        val s2 = snapshot(2_000L, 0, 0)
        holdingSnapshot(s1, vti, value = 120L, cost = 100L)
        holdingSnapshot(s1, null, value = 50L, cost = 80L) // a migrated row with no holding id
        holdingSnapshot(s2, vti, value = 1L, cost = 1L)

        val rows = performance.getHoldingSnapshotsForDate(1_000L).sortedBy { it.value }

        assertEquals(listOf(0L, vti), rows.map { it.holdingId })
        assertEquals(listOf(-30L, 20L), rows.map { it.gainLoss })
    }

    // --- performance metrics ---

    @Test
    fun `metrics are null when there are no snapshots in the window`() = runTest {
        snapshot(now - 40 * day, 100, 100)

        assertNull(performance.calculatePerformanceMetrics(TimeRange.ONE_MONTH))
    }

    @Test
    fun `metrics chain period returns and report water marks and volatility`() = runTest {
        val t = now
        snapshot(t - 20 * day, 1_000_00L, 1_000_00L)
        snapshot(t - 10 * day, 1_100_00L, 1_000_00L) // +10%
        snapshot(t - 1 * day, 990_00L, 1_000_00L)    // -10%
        snapshot(t - 45 * day, 1L, 1L)               // outside 1M

        val m = assertNotNull(performance.calculatePerformanceMetrics(TimeRange.ONE_MONTH))

        assertEquals(1_000_00L, m.startValue)
        assertEquals(990_00L, m.endValue)
        assertEquals(-10_00L, m.totalReturn)
        assertEquals(-1.0, m.totalReturnPercent, 1e-9)   // 1.1 * 0.9 - 1
        assertEquals(-1.0, m.timeWeightedReturn, 1e-9)   // < 1 year: not annualized
        assertEquals(1_100_00L, m.highWaterMark)
        assertEquals(990_00L, m.lowWaterMark)
        assertEquals(10.0, m.volatility, 1e-9)           // returns +0.1, -0.1 -> sd 0.1
    }

    @Test
    fun `a deposit between snapshots is not counted as return`() = runTest {
        val t = now
        snapshot(t - 5 * day, 1_000_00L, 1_000_00L)
        snapshot(t - 1 * day, 1_500_00L, 1_500_00L) // $500 of new money, no market change

        val m = performance.calculatePerformanceMetrics(TimeRange.ONE_WEEK)!!

        assertEquals(0L, m.totalReturn)
        assertEquals(0.0, m.totalReturnPercent, 1e-9)
    }

    @Test
    fun `a single snapshot has zero return and zero volatility`() = runTest {
        snapshot(now - day, 500_00L, 400_00L)

        val m = performance.calculatePerformanceMetrics(TimeRange.ONE_WEEK)!!

        assertEquals(0.0, m.totalReturnPercent, 0.0)
        assertEquals(0.0, m.volatility, 0.0)
        assertEquals(500_00L, m.highWaterMark)
        assertEquals(500_00L, m.lowWaterMark)
    }

    @Test
    fun `a period starting from a zero-value portfolio contributes no return`() = runTest {
        val t = now
        snapshot(t - 3 * day, 0L, 0L)
        snapshot(t - 1 * day, 100_00L, 100_00L)

        assertEquals(0.0, performance.calculatePerformanceMetrics(TimeRange.ONE_WEEK)!!.totalReturnPercent, 0.0)
    }

    @Test
    fun `returns over at least a year are annualized`() = runTest {
        val t = now
        snapshot(t - 731 * day, 100_00L, 100_00L)
        snapshot(t - 1 * day, 121_00L, 100_00L) // +21% over exactly 730 days

        val m = performance.calculatePerformanceMetrics(TimeRange.ALL_TIME)!!

        assertEquals(21.0, m.totalReturnPercent, 1e-9)
        assertEquals(10.0, m.timeWeightedReturn, 1e-9) // 1.21^(1/2) - 1
    }

    @Test
    fun `adding an already-appreciated position on a flat day is not a gain`() = runTest {
        val t = now
        val a = holding("A", 1.0, 1L)
        val b = holding("B", 1.0, 1L)
        val s1 = snapshot(t - 2 * day, 1_000_00L, 1_000_00L)
        holdingSnapshot(s1, a, value = 1_000_00L, cost = 1_000_00L)
        // B (cost $2,000, worth $6,000) is entered; A is unchanged.
        val s2 = snapshot(t - 1 * day, 7_000_00L, 3_000_00L)
        holdingSnapshot(s2, a, value = 1_000_00L, cost = 1_000_00L)
        holdingSnapshot(s2, b, value = 6_000_00L, cost = 2_000_00L)

        val m = performance.calculatePerformanceMetrics(TimeRange.ONE_WEEK)!!

        assertEquals(0.0, m.totalReturnPercent, 1e-9)
    }

    @Test
    fun `removing a position on a flat day is not a loss`() = runTest {
        val t = now
        val a = holding("A", 1.0, 1L)
        val b = holding("B", 1.0, 1L)
        val s1 = snapshot(t - 2 * day, 7_000_00L, 3_000_00L)
        holdingSnapshot(s1, a, value = 1_000_00L, cost = 1_000_00L)
        holdingSnapshot(s1, b, value = 6_000_00L, cost = 2_000_00L)
        // B is deleted (today the only way to "sell"); A is unchanged.
        val s2 = snapshot(t - 1 * day, 1_000_00L, 1_000_00L)
        holdingSnapshot(s2, a, value = 1_000_00L, cost = 1_000_00L)

        val m = performance.calculatePerformanceMetrics(TimeRange.ONE_WEEK)!!

        assertEquals(0.0, m.totalReturnPercent, 1e-9)
        assertEquals(0L, m.totalReturn)
    }

    @Test
    fun `a held position's move is measured against that position alone`() = runTest {
        val t = now
        val a = holding("A", 1.0, 1L)
        val b = holding("B", 1.0, 1L)
        val s1 = snapshot(t - 2 * day, 1_000_00L, 1_000_00L)
        holdingSnapshot(s1, a, value = 1_000_00L, cost = 1_000_00L)
        // A gains 10% while B (cost $2,000, worth $6,000) is entered.
        val s2 = snapshot(t - 1 * day, 7_100_00L, 3_000_00L)
        holdingSnapshot(s2, a, value = 1_100_00L, cost = 1_000_00L)
        holdingSnapshot(s2, b, value = 6_000_00L, cost = 2_000_00L)

        val m = performance.calculatePerformanceMetrics(TimeRange.ONE_WEEK)!!

        assertEquals(10.0, m.totalReturnPercent, 1e-9)
        assertEquals(100_00L, m.totalReturn)
    }

    // --- chart data ---

    @Test
    fun `portfolio chart points carry gain and percent against cost, within the range`() = runTest {
        val t = now
        snapshot(t - 40 * day, 1L, 1L) // outside 1M
        snapshot(t - 2 * day, 1_250_00L, 1_000_00L)
        snapshot(t - 1 * day, 50_00L, 0L) // zero cost: no percentage

        val chart = performance.getPerformanceChartData(TimeRange.ONE_MONTH)

        assertEquals(TimeRange.ONE_MONTH, chart.timeRange)
        assertEquals(listOf(250_00L, 50_00L), chart.dataPoints.map { it.gainLoss })
        assertEquals(listOf(25.0, 0.0), chart.dataPoints.map { it.gainLossPercent })
    }

    @Test
    fun `holding chart percent is zero when the holding has no cost basis`() = runTest {
        val vti = holding("VTI", 1.0, 1L)
        holdingSnapshot(snapshot(now - day, 0, 0), vti, value = 10_00L, cost = 0L)

        val point = performance.getHoldingChartData(vti, TimeRange.ONE_WEEK).dataPoints.single()

        assertEquals(10_00L, point.gainLoss)
        assertEquals(0.0, point.gainLossPercent, 0.0)
    }

    // --- summary / holding performance ---

    private suspend fun twoPricedHoldings(): Pair<Long, Long> {
        val t = now
        val a = holding("AAA", shares = 10.0, cost = 1_000_00L, name = "Alpha")
        val b = holding("BBB", shares = 5.0, cost = 1_000_00L, name = "Beta")
        investments.updatePrice("AAA", 100_00L, t - day)
        investments.updatePrice("AAA", 110_00L, t)
        investments.updatePrice("BBB", 200_00L, t - day)
        investments.updatePrice("BBB", 190_00L, t)
        return a to b
    }

    @Test
    fun `summary totals value, gain and day change across holdings`() = runTest {
        twoPricedHoldings()

        val s = performance.getPerformanceSummary()

        assertEquals(2_050_00L, s.totalValue)       // 10*110 + 5*190
        assertEquals(2_000_00L, s.totalCostBasis)
        assertEquals(50_00L, s.totalGainLoss)
        assertEquals(2.5, s.totalGainLossPercent, 1e-9)
        assertEquals(50_00L, s.dayChange)           // +100 - 50
        assertEquals(2.5, s.dayChangePercent, 1e-9) // 50 / 2000
        assertEquals("AAA", s.bestPerformer!!.symbol)
        assertEquals("BBB", s.worstPerformer!!.symbol)
        assertEquals(listOf("AAA", "BBB"), s.topHoldings.map { it.symbol })
    }

    @Test
    fun `an empty portfolio summarizes to zero without dividing by zero`() = runTest {
        val s = performance.getPerformanceSummary()

        assertEquals(0L, s.totalValue)
        assertEquals(0.0, s.totalGainLossPercent, 0.0)
        assertEquals(0.0, s.dayChangePercent, 0.0)
        assertNull(s.bestPerformer)
    }

    @Test
    fun `the summary lists at most five top holdings by allocation`() = runTest {
        listOf(1, 2, 3, 4, 5, 6).forEach { n ->
            holding("S$n", shares = n.toDouble(), cost = 1L)
            investments.updatePrice("S$n", 100L, now)
        }

        val top = performance.getPerformanceSummary().topHoldings

        assertEquals(listOf("S6", "S5", "S4", "S3", "S2"), top.map { it.symbol })
    }

    @Test
    fun `holding performance reports value, gain, day change and allocation`() = runTest {
        val (a, _) = twoPricedHoldings()

        val p = performance.getHoldingPerformance(a)!!

        assertEquals("Alpha", p.name)
        assertEquals(110_00L, p.currentPrice)
        assertEquals(1_100_00L, p.currentValue)
        assertEquals(100_00L, p.gainLoss)
        assertEquals(10.0, p.gainLossPercent, 1e-9)
        assertEquals(100_00L, p.dayChange)
        assertEquals(10.0, p.dayChangePercent, 1e-9)
        assertEquals(1_100.0 / 2_050.0 * 100.0, p.allocation, 1e-9)
    }

    @Test
    fun `a holding with one price has no day change`() = runTest {
        val id = holding("ONE", shares = 2.0, cost = 0L)
        investments.updatePrice("ONE", 50_00L, now)

        val p = performance.getHoldingPerformance(id)!!

        assertEquals(0L, p.dayChange)
        assertEquals(0.0, p.dayChangePercent, 0.0)
        assertEquals(0.0, p.gainLossPercent, 0.0) // no cost basis
        assertEquals(100.0, p.allocation, 1e-9)
    }

    @Test
    fun `performance for an unknown holding is null`() = runTest {
        assertNull(performance.getHoldingPerformance(12_345L))
    }

    @Test
    fun `all-holding performance allocations add up to 100 percent`() = runTest {
        twoPricedHoldings()

        val all = performance.getAllHoldingPerformance().first()

        assertEquals(100.0, all.sumOf { it.allocation }, 1e-9)
    }

    // --- dividends ---

    private suspend fun dividend(holdingId: Long, date: Long, amount: Long, reinvested: Boolean = false) =
        performance.recordDividend(
            DividendEvent(holdingId = holdingId, symbol = "VTI", paymentDate = date, amount = amount, perShare = 10L, shares = 1.0, isReinvested = reinvested)
        )

    @Test
    fun `dividends in a date range include both ends, newest first`() = runTest {
        val id = holding("VTI", 1.0, 1L)
        dividend(id, 999L, 1L)
        dividend(id, 1_000L, 10L)
        dividend(id, 3_000L, 30L)
        dividend(id, 2_000L, 20L)
        dividend(id, 3_001L, 1L)

        val list = performance.getDividends(1_000L, 3_000L).first()

        assertEquals(listOf(3_000L, 2_000L, 1_000L), list.map { it.paymentDate })
        assertEquals(listOf(30L, 20L, 10L), list.map { it.amount })
    }

    @Test
    fun `total dividends sum one holding only`() = runTest {
        val a = holding("VTI", 1.0, 1L)
        val b = holding("BND", 1.0, 1L)
        dividend(a, 1L, 12_34L)
        dividend(a, 2L, 5_00L)
        dividend(b, 3L, 99_99L)

        assertEquals(17_34L, performance.getTotalDividends(a))
    }

    @Test
    fun `a holding with no dividends totals zero`() = runTest {
        assertEquals(0L, performance.getTotalDividends(holding("VTI", 1.0, 1L)))
    }

    @Test
    fun `a reinvested dividend at a zero price does not change the position`() = runTest {
        val id = holding("VTI", 10.0, 1_000_00L)
        investments.updatePrice("VTI", 0L, now)

        dividend(id, 1L, 10_00L, reinvested = true)

        val h = investments.getHoldingById(id)!!
        assertEquals(10.0, h.shares, 0.0)
        assertEquals(1_000_00L, h.costBasis)
        assertEquals(1, performance.getHoldingDividends(id).first().size)
    }

    @Test
    fun `a reinvested dividend for a position without lots does not create lots`() = runTest {
        // Legacy holding (no lots): only the holding row changes.
        val id = holding("VTI", 10.0, 1_000_00L)
        investments.updatePrice("VTI", 50_00L, now)

        dividend(id, 1L, 25_00L, reinvested = true)

        assertEquals(10.5, investments.getHoldingById(id)!!.shares, 1e-9)
        assertEquals(0L, transaction(database) { com.financeapp.db.schema.HoldingLots.selectAll().count() })
    }
}
