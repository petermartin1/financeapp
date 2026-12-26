package com.financeapp.ui.investments

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.PerformanceSummary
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** PerformanceTabViewModel over real repositories (H2) and a mocked Yahoo endpoint. */
@OptIn(ExperimentalCoroutinesApi::class)
class PerformanceTabViewModelTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private lateinit var performance: PerformanceRepositoryImpl
    private lateinit var refreshService: PriceRefreshService
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val quotes = mutableMapOf<String, String>()
    private val vms = mutableListOf<PerformanceTabViewModel>()
    private val day = 86_400_000L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database)
        val (client, _) = mockYahooClient { request ->
            quotes[request.yahooSymbol]?.let { respondJson(yahooChartJson(price = it)) }
                ?: respondJson("{}", HttpStatusCode.NotFound)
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

    private fun viewModel(repo: PerformanceRepository = performance) =
        PerformanceTabViewModel(repo, refreshService).also { vms += it }

    private suspend fun pricedHolding(symbol: String, shares: Double, cost: Long, price: Long) {
        investments.insertHolding(Holding(accountId = database.insertAccountRow(), symbol = symbol, name = symbol, shares = shares, costBasis = cost))
        investments.updatePrice(symbol, price, System.currentTimeMillis())
    }

    private fun snapshotDaysAgo(days: Long, value: Long, cost: Long) = transaction(database) {
        PortfolioSnapshots.insert {
            it[date] = System.currentTimeMillis() - days * day
            it[totalValue] = value
            it[totalCostBasis] = cost
            it[totalGainLoss] = value - cost
            it[snapshotType] = "DAILY"
        }
    }

    @Test
    fun `opening the tab loads the summary, holdings and one-month metrics`() = runTest {
        pricedHolding("VTI", shares = 4.0, cost = 800_00L, price = 250_00L)
        snapshotDaysAgo(10, 900_00L, 800_00L)
        snapshotDaysAgo(2, 990_00L, 800_00L)

        val vm = viewModel()
        val metrics = awaitValue(vm.performanceMetrics) { it != null }!!

        // Summary, holdings and chart load independently of the metrics: wait for each (TODO 0.69).
        assertEquals(1_000_00L, awaitValue(vm.performanceSummary) { it != null }!!.totalValue)
        assertEquals(listOf("VTI"), awaitValue(vm.allHoldingPerformance) { it.isNotEmpty() }.map { it.symbol })
        assertEquals(TimeRange.ONE_MONTH, metrics.timeRange)
        assertEquals(90_00L, metrics.totalReturn)
        assertEquals(2, awaitValue(vm.chartData) { it != null }!!.dataPoints.size)
        assertFalse(awaitValue(vm.isLoading) { !it })
    }

    @Test
    fun `choosing a longer range reloads metrics and chart for that range`() = runTest {
        snapshotDaysAgo(100, 500_00L, 500_00L) // only inside 1Y
        snapshotDaysAgo(5, 600_00L, 500_00L)
        val vm = viewModel()
        awaitValue(vm.chartData) { it != null }
        assertEquals(1, vm.chartData.value!!.dataPoints.size)

        vm.selectTimeRange(TimeRange.ONE_YEAR)

        val chart = awaitValue(vm.chartData) { it?.timeRange == TimeRange.ONE_YEAR }!!
        assertEquals(2, chart.dataPoints.size)
        assertEquals(TimeRange.ONE_YEAR, vm.selectedTimeRange.value)
        assertEquals(100_00L, awaitValue(vm.performanceMetrics) { it?.timeRange == TimeRange.ONE_YEAR }!!.totalReturn)
    }

    @Test
    fun `creating a snapshot records it and reloads the chart`() = runTest {
        pricedHolding("VTI", shares = 2.0, cost = 100_00L, price = 75_00L)
        val vm = viewModel()
        awaitValue(vm.chartData) { it != null }
        assertEquals(0, vm.chartData.value!!.dataPoints.size)

        vm.createSnapshot()

        val chart = awaitValue(vm.chartData) { it != null && it.dataPoints.isNotEmpty() }!!
        assertEquals(150_00L, chart.dataPoints.single().value)
        assertEquals(50_00L, chart.dataPoints.single().gainLoss)
    }

    @Test
    fun `refreshing prices reloads the summary with the new quotes`() = runTest {
        pricedHolding("VTI", shares = 2.0, cost = 100_00L, price = 50_00L)
        val vm = viewModel()
        awaitValue(vm.performanceSummary) { it?.totalValue == 100_00L }
        quotes["VTI"] = "80.00"

        vm.refreshPrices()

        assertEquals(160_00L, awaitValue(vm.performanceSummary) { it?.totalValue != 100_00L }!!.totalValue)
    }

    @Test
    fun `a load failure shows an error that can be dismissed`() = runTest {
        val failing = object : PerformanceRepository by performance {
            override suspend fun getPerformanceSummary(): PerformanceSummary = throw IllegalStateException("database is locked")
        }
        val vm = viewModel(failing)

        assertEquals("database is locked", awaitValue(vm.error) { it != null })
        assertFalse(awaitValue(vm.isLoading) { !it })

        vm.clearError()
        assertNull(vm.error.value)
    }

    @Test
    fun `a failing snapshot shows an error`() = runTest {
        val failing = object : PerformanceRepository by performance {
            override suspend fun createPortfolioSnapshot(snapshotType: com.financeapp.domain.model.SnapshotType): Long =
                throw IllegalStateException("disk full")
        }
        val vm = viewModel(failing)
        awaitValue(vm.chartData) { it != null }

        vm.createSnapshot()

        assertEquals("Your disk is full. Free up some space, then try again.", awaitValue(vm.error) { it != null })
    }

    @Test
    fun `a failing range load shows an error`() = runTest {
        val failing = object : PerformanceRepository by performance {
            override suspend fun calculatePerformanceMetrics(timeRange: TimeRange) =
                if (timeRange == TimeRange.ONE_YEAR) throw IllegalStateException("query failed") else null
        }
        val vm = viewModel(failing)
        awaitValue(vm.isLoading) { !it }

        vm.selectTimeRange(TimeRange.ONE_YEAR)

        assertEquals("query failed", awaitValue(vm.error) { it != null })
    }

    @Test
    fun `the summary follows holdings added after the tab was opened`() = runTest {
        val vm = viewModel()
        awaitValue(vm.isLoading) { !it }

        pricedHolding("VTI", shares = 1.0, cost = 10_00L, price = 20_00L)

        assertEquals(20_00L, awaitValue(vm.performanceSummary, timeoutMs = 2_000) { it?.totalValue == 20_00L }!!.totalValue)
    }

    @Test
    fun `a slow earlier range never overwrites the one chosen last`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowFinished = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowAll = object : PerformanceRepository by performance {
            override suspend fun calculatePerformanceMetrics(timeRange: TimeRange) =
                performance.calculatePerformanceMetrics(timeRange).also {
                    if (timeRange == TimeRange.ALL_TIME) try {
                        slowStarted.complete(Unit)
                        gate.await()
                    } finally {
                        slowFinished.complete(Unit)
                    }
                }
        }
        snapshotDaysAgo(100, 500_00L, 500_00L)
        snapshotDaysAgo(2, 600_00L, 500_00L)
        val vm = viewModel(slowAll)
        awaitValue(vm.isLoading) { !it }

        vm.selectTimeRange(TimeRange.ALL_TIME)
        slowStarted.await()
        vm.selectTimeRange(TimeRange.ONE_WEEK)
        awaitValue(vm.chartData) { it?.timeRange == TimeRange.ONE_WEEK }
        gate.complete(Unit)
        slowFinished.await()
        kotlinx.coroutines.withContext(Dispatchers.Default) { kotlinx.coroutines.delay(200) }

        assertEquals(TimeRange.ONE_WEEK, vm.performanceMetrics.value?.timeRange)
        assertEquals(TimeRange.ONE_WEEK, vm.chartData.value?.timeRange)
        assertNull(vm.error.value)
    }
}
