package com.financeapp.ui.investments

import com.financeapp.test.setTestMain
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.DividendEvent
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingPerformance
import com.financeapp.domain.model.TimeRange
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.service.PriceRefreshService
import com.financeapp.test.InMemoryPreferencesStore
import com.financeapp.test.awaitValue
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import com.financeapp.test.mockYahooClient
import com.financeapp.test.respondJson
import com.financeapp.test.yahooChartJson
import com.financeapp.test.yahooSymbol
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** HoldingDetailViewModel over real repositories (H2) and a mocked Yahoo endpoint. */
@OptIn(ExperimentalCoroutinesApi::class)
class HoldingDetailViewModelIntegrationTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private lateinit var performance: PerformanceRepositoryImpl
    private lateinit var refreshService: PriceRefreshService
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val quotes = mutableMapOf<String, String>()
    private val vms = mutableListOf<HoldingDetailViewModel>()
    private val day = 86_400_000L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database)
        val (client, _) = mockYahooClient { request ->
            quotes[request.yahooSymbol]?.let { respondJson(yahooChartJson(price = it)) }
                ?: respondJson("{}", HttpStatusCode.ServiceUnavailable)
        }
        val quoteRepository = QuoteRepositoryImpl(client, investments, InMemoryPreferencesStore())
        performance = PerformanceRepositoryImpl(database, investments, quoteRepository)
        refreshService = PriceRefreshService(quoteRepository, investments, serviceScope)
    }

    @AfterTest
    fun tearDown() {
        vms.forEach { it.onDispose() }
        serviceScope.cancel()
        Dispatchers.resetTestMain()
        database.clearAllTables()
    }

    private fun viewModel(holdingId: Long, repo: PerformanceRepository = performance) =
        HoldingDetailViewModel(holdingId, investments, repo, refreshService).also { vms += it }

    /** A holding bought as one lot: [shares] for [cost], optionally priced. */
    private suspend fun purchase(symbol: String, shares: Double, cost: Long, price: Long? = null): Long {
        val id = investments.addHoldingPurchase(database.insertAccountRow(), symbol, "$symbol Inc", shares, cost, 1_000L, "Initial", null)
        if (price != null) investments.updatePrice(symbol, price, System.currentTimeMillis())
        return id
    }

    @Test
    fun `opening a holding loads its performance and lots`() = runTest {
        val id = purchase("VTI", shares = 4.0, cost = 800_00L, price = 250_00L)

        val vm = viewModel(id)
        val perf = awaitValue(vm.holdingPerformance) { it != null }!!

        assertEquals("VTI", perf.symbol)
        assertEquals(1_000_00L, perf.currentValue)
        assertEquals(200_00L, perf.gainLoss)
        assertEquals(1, awaitValue(vm.lots) { it.isNotEmpty() }.size)
        assertEquals(TimeRange.ONE_MONTH, awaitValue(vm.chartData) { it != null }!!.timeRange)
    }

    @Test
    fun `lot analytics value each lot at the current price`() = runTest {
        val id = purchase("VTI", shares = 2.0, cost = 150_00L, price = 100_00L)
        investments.addHoldingPurchase(investments.getHoldingById(id)!!.accountId, "VTI", null, 1.0, 120_00L, 2_000L, null, null)

        val vm = viewModel(id)
        val analytics = awaitValue(vm.lotAnalytics) { list -> list.size == 2 && list.all { it.marketValue != null } }

        assertEquals(listOf(200_00L, 100_00L), analytics.map { it.marketValue })
        assertEquals(listOf(50_00L, -20_00L), analytics.map { it.gainLoss })
        assertEquals(33.333333333, analytics[0].gainLossPercent!!, 1e-6)
        assertEquals(-16.666666667, analytics[1].gainLossPercent!!, 1e-6)
    }

    @Test
    fun `a lot bought back within 30 days of a loss sale carries the disallowed loss`() = runTest {
        val jan2 = LocalDate(2025, 1, 2).toStoredMillis()
        val mar1 = LocalDate(2025, 3, 1).toStoredMillis()
        val mar10 = LocalDate(2025, 3, 10).toStoredMillis()
        val account = database.insertAccountRow()
        val first = investments.addHoldingPurchase(account, "VTI", "VTI", 10.0, 1_000_00L, jan2, null, null)
        investments.sellShares(first, 10.0, 800_00L, mar1)            // $200 loss
        val id = investments.addHoldingPurchase(account, "VTI", "VTI", 10.0, 800_00L, mar10, null, null)
        investments.updatePrice("VTI", 90_00L, System.currentTimeMillis())

        val vm = viewModel(id)
        val lot = awaitValue(vm.lotAnalytics) { list -> list.singleOrNull()?.let { it.marketValue != null && it.washSaleAdjustment != 0L } == true }.single()

        assertEquals(200_00L, lot.washSaleAdjustment)
        assertEquals(1_000_00L, lot.adjustedCostBasis)
        assertEquals(-100_00L, lot.gainLoss)              // $900 value against $1,000 adjusted basis
        assertEquals(LocalDate(2025, 1, 11), lot.washHoldingStart)
    }

    @Test
    fun `without a price lots have no market value or gain`() = runTest {
        val id = purchase("NEWCO", shares = 2.0, cost = 150_00L)

        val vm = viewModel(id)
        val lot = awaitValue(vm.lotAnalytics) { it.isNotEmpty() }.single()

        assertNull(vm.holdingPerformance.value)
        assertNull(lot.marketValue)
        assertNull(lot.gainLoss)
        assertNull(lot.gainLossPercent)
    }

    @Test
    fun `dividends are listed newest first`() = runTest {
        val id = purchase("VTI", shares = 1.0, cost = 1L, price = 1L)
        listOf(1_000L, 3_000L, 2_000L).forEach {
            performance.recordDividend(DividendEvent(holdingId = id, symbol = "VTI", paymentDate = it, amount = it, perShare = 1L, shares = 1.0))
        }

        val vm = viewModel(id)

        assertEquals(listOf(3_000L, 2_000L, 1_000L), awaitValue(vm.dividends) { it.size == 3 }.map { it.paymentDate })
    }

    @Test
    fun `choosing a time range reloads the holding chart for it`() = runTest {
        val id = purchase("VTI", shares = 1.0, cost = 100_00L, price = 100_00L)
        transaction(database) {
            val snap = PortfolioSnapshots.insertAndGetId {
                it[date] = System.currentTimeMillis() - 100 * day
                it[totalValue] = 0L; it[totalCostBasis] = 0L; it[totalGainLoss] = 0L
            }
            HoldingSnapshots.insert {
                it[portfolioSnapshotId] = snap; it[holdingId] = id.toInt(); it[symbol] = "VTI"
                it[shares] = 1.0; it[costBasis] = 100_00L; it[marketValue] = 90_00L; it[price] = 90_00L
            }
        }
        val vm = viewModel(id)
        assertEquals(0, awaitValue(vm.chartData) { it != null }!!.dataPoints.size)

        vm.selectTimeRange(TimeRange.SIX_MONTHS)

        val chart = awaitValue(vm.chartData) { it?.timeRange == TimeRange.SIX_MONTHS }!!
        assertEquals(listOf(-10_00L), chart.dataPoints.map { it.gainLoss })
    }

    @Test
    fun `refreshing the price reloads performance with the new quote`() = runTest {
        val id = purchase("VTI", shares = 2.0, cost = 100_00L, price = 50_00L)
        val vm = viewModel(id)
        awaitValue(vm.holdingPerformance) { it != null }
        quotes["VTI"] = "75.50"

        vm.refreshPrice()

        assertEquals(151_00L, awaitValue(vm.holdingPerformance) { it?.currentPrice == 75_50L }!!.currentValue)
    }

    @Test
    fun `a failed price refresh shows an error that can be dismissed`() = runTest {
        val id = purchase("VTI", shares = 1.0, cost = 1L, price = 1L)
        val vm = viewModel(id)
        awaitValue(vm.holdingPerformance) { it != null }

        vm.refreshPrice()

        assertTrue(awaitValue(vm.error) { it != null }!!.contains("VTI"))
        vm.clearError()
        assertNull(vm.error.value)
    }

    @Test
    fun `a load failure is shown as an error`() = runTest {
        val failing = object : PerformanceRepository by performance {
            override suspend fun getHoldingPerformance(holdingId: Long): HoldingPerformance? = throw IllegalStateException("db closed")
        }

        val vm = viewModel(1L, failing)

        assertEquals("db closed", awaitValue(vm.error) { it != null })
        assertEquals(false, awaitValue(vm.isLoading) { !it })
    }

    @Test
    fun `declaring another fund identical updates the open holding's lots, TODO 3-6`() = runTest {
        val account = database.insertAccountRow()
        fun date(m: Int, d: Int) = LocalDate(2025, m, d).toStoredMillis()
        val voo = investments.addHoldingPurchase(account, "VOO", null, 10.0, 1_000_00, date(1, 2), null, null)
        val ivv = investments.addHoldingPurchase(account, "IVV", null, 10.0, 900_00, date(3, 10), null, null)
        investments.sellShares(voo, 10.0, 800_00, date(3, 3))
        val vm = viewModel(ivv)
        assertEquals(0L, awaitValue(vm.lotAnalytics) { it.size == 1 }.single().washSaleAdjustment)

        investments.addIdenticalSymbolGroup(listOf("VOO", "IVV"))
        assertEquals(200_00L, awaitValue(vm.lotAnalytics) { it.single().washSaleAdjustment != 0L }.single().washSaleAdjustment)
    }

    @Test
    fun `lot edits through the detail view update the stored holding`() = runTest {
        val id = purchase("VTI", shares = 1.0, cost = 100_00L, price = 100_00L)
        val vm = viewModel(id)
        awaitValue(vm.lots) { it.size == 1 }

        vm.addLot(LocalDate(2025, 6, 1), "  ", 2.0, 300_00L, "")
        val lots = awaitValue(vm.lots) { it.size == 2 }
        val added = lots.single { it.costBasis == 300_00L }
        assertNull(added.purpose)
        assertNull(added.notes)
        assertEquals(3.0, investments.getHoldingById(id)!!.shares, 1e-9)

        vm.updateLot(added, LocalDate(2025, 6, 2), "Top-up", 2.5, 350_00L, null)
        awaitValue(vm.lots) { l -> l.any { it.costBasis == 350_00L } }
        assertEquals(450_00L, investments.getHoldingById(id)!!.costBasis)

        vm.deleteLot(added.id)
        awaitValue(vm.lots) { it.size == 1 }
        assertEquals(100_00L, investments.getHoldingById(id)!!.costBasis)
    }

    @Test
    fun `saving an unknown-date lot through the detail view confirms its date, TODO 0-44b`() = runTest {
        val id = investments.insertHolding(Holding(accountId = database.insertAccountRow(), symbol = "OLD", name = null, shares = 2.0, costBasis = 200_00L))
        val vm = viewModel(id)
        val lot = awaitValue(vm.lots) { it.size == 1 }.single()
        assertTrue(lot.dateUnknown)

        vm.updateLot(lot, LocalDate(2012, 4, 2), lot.purpose, lot.shares, lot.costBasis, lot.notes)

        val saved = awaitValue(vm.lots) { l -> l.singleOrNull()?.dateUnknown == false }.single()
        assertEquals(LocalDate(2012, 4, 2).toStoredMillis(), saved.acquiredDate)
    }

    @Test
    fun `selling from a chosen lot through the detail view records the sale, TODO 3-1`() = runTest {
        val id = purchase("VTI", shares = 4.0, cost = 400_00L, price = 150_00L)
        val vm = viewModel(id)
        awaitValue(vm.lots) { it.size == 1 }
        vm.addLot(LocalDate(2025, 6, 1), "Second", 2.0, 300_00L, null)
        val second = awaitValue(vm.lots) { it.size == 2 }.single { it.purpose == "Second" }

        vm.sellShares(LocalDate(2025, 7, 1), 1.0, 160_00L, lotId = second.id, depositToCash = false)

        val sale = awaitValue(vm.sales) { it.isNotEmpty() }.single()
        assertEquals(150_00L, sale.costBasis)
        assertEquals(10_00L, sale.gainLoss)
        assertEquals("Second", sale.lotPurpose)
        awaitValue(vm.lots) { l -> l.any { it.purpose == "Second" && it.shares == 1.0 } }
        assertEquals(5.0, investments.getHoldingById(id)!!.shares, 1e-9)
    }

    @Test
    fun `undoing a sale through the detail view puts the lot back, TODO 3-5`() = runTest {
        val id = purchase("VTI", shares = 4.0, cost = 400_00L, price = 150_00L)
        val vm = viewModel(id)
        awaitValue(vm.lots) { it.size == 1 }
        vm.sellShares(LocalDate(2025, 7, 1), 4.0, 600_00L, lotId = null, depositToCash = true)
        val sale = awaitValue(vm.sales) { it.isNotEmpty() }.single()
        awaitValue(vm.lots) { it.isEmpty() }

        vm.undoSale(sale.id)

        awaitValue(vm.sales) { it.isEmpty() }
        val lot = awaitValue(vm.lots) { it.size == 1 }.single()
        assertEquals(4.0, lot.shares, 1e-9)
        assertEquals(400_00L, lot.costBasis)
        assertEquals(4.0, investments.getHoldingById(id)!!.shares, 1e-9)
    }

    @Test
    fun `adding a lot updates the holding's performance figures`() = runTest {
        val id = purchase("VTI", shares = 1.0, cost = 100_00L, price = 100_00L)
        val vm = viewModel(id)
        awaitValue(vm.holdingPerformance) { it != null }

        vm.addLot(LocalDate(2025, 6, 1), null, 1.0, 80_00L, null)

        val perf = awaitValue(vm.holdingPerformance, timeoutMs = 2_000) { it?.costBasis == 180_00L }!!
        assertEquals(2.0, perf.quantity, 1e-9)
        assertEquals(20_00L, perf.gainLoss)
    }

    @Test
    fun `after dispose the view model stops following lot changes`() = runTest {
        val id = purchase("VTI", shares = 1.0, cost = 100_00L)
        val vm = viewModel(id)
        val control = viewModel(id)
        awaitValue(vm.lots) { it.size == 1 }
        awaitValue(control.lots) { it.size == 1 }

        vm.onDispose()
        investments.addHoldingPurchase(investments.getHoldingById(id)!!.accountId, "VTI", null, 1.0, 1L, 2L, null, null)

        awaitValue(control.lots) { it.size == 2 } // a live view model has seen the change by now
        assertEquals(1, vm.lots.value.size)
    }
}
