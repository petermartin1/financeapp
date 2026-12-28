package com.financeapp.ui.investments

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.data.repository.TargetAllocationRepositoryImpl
import com.financeapp.domain.model.Holding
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
import com.financeapp.ui.error.AppErrorBus
import com.financeapp.ui.error.CrashLog
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import com.financeapp.db.schema.Transactions
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** InvestmentViewModel over real repositories (H2) and a mocked Yahoo endpoint. */
@OptIn(ExperimentalCoroutinesApi::class)
class InvestmentViewModelTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private lateinit var refreshService: PriceRefreshService
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val quotes = mutableMapOf<String, String>()
    private val tz = TimeZone.currentSystemDefault()
    private val originalSink = CrashLog.sink

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        CrashLog.sink = {}
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database)
        val (client, _) = mockYahooClient { request ->
            quotes[request.yahooSymbol]?.let { respondJson(yahooChartJson(price = it)) }
                ?: respondJson("{}", HttpStatusCode.NotFound)
        }
        refreshService = PriceRefreshService(QuoteRepositoryImpl(client, investments, InMemoryPreferencesStore()), investments, serviceScope)
    }

    @AfterTest
    fun tearDown() {
        serviceScope.cancel()
        CrashLog.sink = originalSink
        Dispatchers.resetTestMain()
        database.clearAllTables()
    }

    /** Builds the VM after the accounts exist (the account repository loads them on start). */
    private val targets by lazy { TargetAllocationRepositoryImpl(database) }

    private fun viewModel() = InvestmentViewModel(investments, AccountRepositoryImpl(database), refreshService, targets)

    private suspend fun InvestmentViewModel.awaitState(predicate: (InvestmentUiState) -> Boolean) =
        awaitValue(uiState, predicate = predicate)

    private suspend fun hold(accountId: Long, symbol: String, shares: Double, cost: Long, price: Long? = null): Long {
        val id = investments.insertHolding(Holding(accountId = accountId, symbol = symbol, name = null, shares = shares, costBasis = cost))
        if (price != null) investments.updatePrice(symbol, price, System.currentTimeMillis())
        return id
    }

    @Test
    fun `totals count only holdings with a price and keep the unpriced one listed`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "PRICED", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        hold(account, "UNPRICED", shares = 3.0, cost = 500_00L)

        val state = viewModel().awaitState { it.portfolio.holdings.size == 2 && !it.isLoading }

        assertEquals(1_000_00L, state.portfolio.totalCostBasis)
        assertEquals(1_200_00L, state.portfolio.totalMarketValue)
        assertEquals(200_00L, state.portfolio.totalGainLoss)
        assertEquals(20.0, state.portfolio.totalGainLossPercent, 1e-9)
    }

    // TODO 3.7

    private suspend fun trade(account: Long, id: String, action: com.financeapp.domain.model.InvestmentAction, symbol: String, shares: Double, cents: Long) =
        investments.importInvestmentTransactions(
            account,
            listOf(com.financeapp.domain.model.ImportedInvestmentTransaction(id, LocalDate(2024, 1, 5), action, symbol, null, shares, cents))
        )

    @Test
    fun `what is owed on short sales comes off the value and the cash to rebalance`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "LONG", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        trade(account, "S1", com.financeapp.domain.model.InvestmentAction.SELL_SHORT, "GME", 10.0, 500_00)
        trade(account, "S2", com.financeapp.domain.model.InvestmentAction.SELL_SHORT, "NOPRICE", 1.0, 70_00)
        investments.updatePrice("GME", 40_00, System.currentTimeMillis())

        val state = viewModel().awaitState { it.portfolio.shorts.size == 2 }

        assertEquals(1_200_00L - 400_00 - 70_00, state.portfolio.totalMarketValue)
        assertEquals(1_000_00L, state.portfolio.totalCostBasis)
        assertEquals(200_00L + 100_00, state.portfolio.totalGainLoss)
        assertEquals(20.0, state.portfolio.totalGainLossPercent, 1e-9)
        assertEquals(listOf("LONG" to 100.0), state.assetAllocation.map { it.symbol to it.percentage })
        assertEquals(570_00L - 470_00, state.rebalance.cashCents)
    }

    @Test
    fun `a portfolio loss gives a negative gain and percentage`() = runTest {
        hold(database.insertAccountRow(), "DOWN", shares = 4.0, cost = 400_00L, price = 75_00L)

        val state = viewModel().awaitState { it.portfolio.holdings.isNotEmpty() }

        assertEquals(-100_00L, state.portfolio.totalGainLoss)
        assertEquals(-25.0, state.portfolio.totalGainLossPercent, 1e-9)
    }

    @Test
    fun `allocation is sorted by market value with each share of the total`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "SMALL", shares = 1.0, cost = 1L, price = 1_000_00L)
        hold(account, "BIG", shares = 3.0, cost = 1L, price = 1_000_00L)
        hold(account, "NOPRICE", shares = 3.0, cost = 1L)

        val state = viewModel().awaitState { it.assetAllocation.isNotEmpty() }

        assertEquals(listOf("BIG", "SMALL"), state.assetAllocation.map { it.symbol })
        assertEquals(listOf(75.0, 25.0), state.assetAllocation.map { it.percentage })
        assertEquals(listOf(3_000_00L, 1_000_00L), state.assetAllocation.map { it.marketValue })
    }

    @Test
    fun `with no priced holdings there is no allocation and no division by zero`() = runTest {
        hold(database.insertAccountRow(), "NOPRICE", shares = 1.0, cost = 100L)

        val state = viewModel().awaitState { it.portfolio.holdings.isNotEmpty() }

        assertTrue(state.assetAllocation.isEmpty())
        assertEquals(0.0, state.portfolio.totalGainLossPercent, 0.0)
    }

    @Test
    fun `only investment accounts are offered for new holdings`() = runTest {
        val brokerage = database.insertAccountRow("Brokerage", type = "INVESTMENT")
        database.insertAccountRow("Checking", type = "CHECKING")

        val state = viewModel().awaitState { it.investmentAccounts.isNotEmpty() }

        assertEquals(listOf(brokerage to "Brokerage"), state.investmentAccounts)
    }

    @Test
    fun `adding a holding stores a lot dated at UTC midnight with blanks as null`() = runTest {
        val account = database.insertAccountRow()
        val vm = viewModel()

        vm.addHolding(account, "VTI", "  ", 2.5, 500_00L, LocalDate(2024, 2, 29), "", " ")
        val state = vm.awaitState { it.portfolio.holdings.isNotEmpty() }

        val holding = state.portfolio.holdings.single().holding
        assertEquals("VTI", holding.symbol)
        assertNull(holding.name)
        assertEquals(500_00L, holding.costBasis)
        val lot = investments.getLots(holding.id).first().single()
        assertEquals(LocalDateTime(2024, 2, 29, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(), lot.acquiredDate)
        assertNull(lot.purpose)
        assertNull(lot.notes)
    }

    @Test
    fun `holdings and lots paid from cash debit the account, TODO 0-4`() = runTest {
        val account = database.insertAccountRow()
        val vm = viewModel()

        vm.addHolding(account, "VTI", null, 2.0, 500_00L, LocalDate(2024, 2, 29), null, null, paidFromCash = true)
        val id = vm.awaitState { it.portfolio.holdings.isNotEmpty() }.portfolio.holdings.single().holding.id
        vm.addLot(id, LocalDate(2025, 1, 2), null, 1.0, 300_00L, null, paidFromCash = true)
        vm.awaitState { it.portfolio.holdings.singleOrNull()?.holding?.costBasis == 800_00L }

        val amounts = transaction(database) {
            Transactions.selectAll().where { Transactions.accountId eq account.toInt() }.map { it[Transactions.amount] }.sorted()
        }
        assertEquals(listOf(-500_00L, -300_00L), amounts)
    }

    @Test
    fun `a sale draws down the lots, records the gain and deposits the proceeds, TODO 3-1`() = runTest {
        val account = database.insertAccountRow()
        val vm = viewModel()
        vm.addHolding(account, "VTI", null, 4.0, 400_00L, LocalDate(2024, 1, 2), null, null)
        val id = vm.awaitState { it.portfolio.holdings.isNotEmpty() }.portfolio.holdings.single().holding.id

        vm.sellShares(id, LocalDate(2025, 3, 3), 1.0, 150_00L, lotId = null, depositToCash = true)

        vm.awaitState { it.portfolio.holdings.singleOrNull()?.holding?.shares == 3.0 }
        val sale = withContext(Dispatchers.Default) { withTimeout(5_000) { vm.observeSales(id).first { it.isNotEmpty() } } }.single()
        assertEquals(100_00L, sale.costBasis)
        assertEquals(50_00L, sale.gainLoss)
        assertEquals(LocalDateTime(2025, 3, 3, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(), sale.saleDate)
        val credits = transaction(database) {
            Transactions.selectAll().where { Transactions.accountId eq account.toInt() }.map { it[Transactions.amount] }
        }
        assertEquals(listOf(150_00L), credits)
    }

    @Test
    fun `undoing a sale puts the shares back and removes the deposit, TODO 3-5`() = runTest {
        val account = database.insertAccountRow()
        val vm = viewModel()
        vm.addHolding(account, "VTI", null, 4.0, 400_00L, LocalDate(2024, 1, 2), null, null)
        val id = vm.awaitState { it.portfolio.holdings.isNotEmpty() }.portfolio.holdings.single().holding.id
        vm.sellShares(id, LocalDate(2025, 3, 3), 1.0, 150_00L, lotId = null, depositToCash = true)
        vm.awaitState { it.portfolio.holdings.singleOrNull()?.holding?.shares == 3.0 }
        val sale = withContext(Dispatchers.Default) { withTimeout(5_000) { vm.observeSales(id).first { it.isNotEmpty() } } }.single()

        vm.undoSale(sale.id)

        vm.awaitState { it.portfolio.holdings.singleOrNull()?.holding?.shares == 4.0 }
        withContext(Dispatchers.Default) { withTimeout(5_000) { vm.observeSales(id).first { it.isEmpty() } } }
        val credits = transaction(database) {
            Transactions.selectAll().where { Transactions.accountId eq account.toInt() }.map { it[Transactions.amount] }
        }
        assertEquals(emptyList(), credits)
    }

    @Test
    fun `a refused undo is reported to the user`() = runTest {
        val vm = viewModel()
        val message = async(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { AppErrorBus.messages.first() } }

        vm.undoSale(9_999L)

        assertTrue(message.await().startsWith("Couldn't undo the sale."), "the user is told the undo failed")
    }

    @Test
    fun `selling more than is held is reported to the user`() = runTest {
        val account = database.insertAccountRow()
        val vm = viewModel()
        vm.addHolding(account, "VTI", null, 1.0, 100_00L, LocalDate(2024, 1, 2), null, null)
        val id = vm.awaitState { it.portfolio.holdings.isNotEmpty() }.portfolio.holdings.single().holding.id
        val message = async(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { AppErrorBus.messages.first() } }

        vm.sellShares(id, LocalDate(2025, 3, 3), 2.0, 300_00L, lotId = null, depositToCash = true)

        assertTrue(message.await().startsWith("Couldn't record the sale."), "the user is told the sale failed")
        assertEquals(1.0, investments.getHoldingById(id)!!.shares)
    }

    @Test
    fun `a failed add is reported to the user`() = runTest {
        val vm = viewModel()
        val message = async(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { AppErrorBus.messages.first() } }

        vm.addHolding(accountId = 9_999L, symbol = "VTI", name = null, shares = 1.0, costBasis = 1L,
            acquiredDate = LocalDate(2024, 1, 1), purpose = null, notes = null) // no such account: FK violation

        assertTrue(message.await().startsWith("Couldn't add the holding."), "the user is told the add failed")
        assertTrue(investments.getAllHoldings().isEmpty())
    }

    @Test
    fun `a manual price update revalues the holding`() = runTest {
        hold(database.insertAccountRow(), "VTI", shares = 2.0, cost = 100_00L, price = 100_00L)
        val vm = viewModel()
        vm.awaitState { it.portfolio.totalMarketValue == 200_00L }

        vm.updatePrice("VTI", 123_45L)

        assertEquals(246_90L, vm.awaitState { it.portfolio.totalMarketValue != 200_00L }.portfolio.totalMarketValue)
    }

    @Test
    fun `a price set by hand is marked manual and use quotes again clears it (TODO 0_44a)`() = runTest {
        hold(database.insertAccountRow(), "VTI", shares = 2.0, cost = 100_00L, price = 100_00L)
        quotes["VTI"] = "61.25"
        val vm = viewModel()
        vm.awaitState { it.portfolio.totalMarketValue == 200_00L }

        vm.updatePrice("VTI", 123_45L)
        assertTrue(vm.awaitState { it.portfolio.holdings.single().isManualPrice }.portfolio.holdings.single().isManualPrice)
        assertEquals(setOf("VTI"), investments.getManuallyPricedSymbols())

        vm.useQuotesAgain("VTI")
        val after = vm.awaitState { !it.portfolio.holdings.single().isManualPrice && it.portfolio.totalMarketValue == 122_50L }
        assertEquals(122_50L, after.portfolio.totalMarketValue)
    }

    @Test
    fun `lot changes through the view model update the holding totals`() = runTest {
        val id = hold(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L, price = 10_00L)
        val vm = viewModel()

        vm.addLot(id, LocalDate(2025, 1, 2), "Buy", 3.0, 25_00L, null)
        vm.awaitState { it.portfolio.totalCostBasis == 25_00L }
        val lot = vm.observeLots(id).first().single()

        vm.updateLot(lot, LocalDate(2025, 1, 3), "Buy (fixed)", 4.0, 32_00L, "note")
        val updated = vm.awaitState { it.portfolio.totalCostBasis == 32_00L }
        assertEquals(40_00L, updated.portfolio.totalMarketValue)
        assertEquals("Buy (fixed)", vm.observeLots(id).first().single().purpose)

        vm.deleteLot(lot.id)
        assertEquals(0L, vm.awaitState { it.portfolio.totalCostBasis == 0L }.portfolio.totalMarketValue)
    }

    @Test
    fun `saving an unknown-date lot confirms its date and clears the holding's call-out, TODO 0-44b`() = runTest {
        val id = investments.insertHolding(Holding(accountId = database.insertAccountRow(), symbol = "OLD", name = null, shares = 2.0, costBasis = 200_00L))
        val vm = viewModel()
        vm.awaitState { s -> s.portfolio.holdings.singleOrNull()?.hasUnknownLotDate == true }
        val lot = vm.observeLots(id).first().single()
        assertTrue(lot.dateUnknown)

        vm.updateLot(lot, LocalDate(2012, 4, 2), lot.purpose, lot.shares, lot.costBasis, lot.notes)

        vm.awaitState { s -> s.portfolio.holdings.singleOrNull()?.hasUnknownLotDate == false }
        assertEquals(false, vm.observeLots(id).first().single().dateUnknown)
    }

    @Test
    fun `renaming and deleting a holding are reflected in the state`() = runTest {
        val id = hold(database.insertAccountRow(), "VTI", shares = 1.0, cost = 1L)
        val vm = viewModel()
        val holding = vm.awaitState { it.portfolio.holdings.isNotEmpty() }.portfolio.holdings.single().holding

        vm.updateHolding(holding.copy(name = "Total Market"))
        vm.awaitState { it.portfolio.holdings.singleOrNull()?.holding?.name == "Total Market" }

        vm.deleteHolding(id)
        assertTrue(vm.awaitState { it.portfolio.holdings.isEmpty() }.portfolio.holdings.isEmpty())
    }

    @Test
    fun `refreshing all prices pulls quotes into the portfolio`() = runTest {
        hold(database.insertAccountRow(), "VTI", shares = 2.0, cost = 100_00L)
        quotes["VTI"] = "61.25"
        val vm = viewModel()
        vm.awaitState { it.portfolio.holdings.isNotEmpty() }

        vm.refreshAllPrices()

        assertEquals(122_50L, vm.awaitState { it.portfolio.totalMarketValue > 0 }.portfolio.totalMarketValue)
        withContext(Dispatchers.Default) { withTimeout(5_000) { vm.lastRefreshTime.first { it != null } } }
    }

    @Test
    fun `the selected tab survives a portfolio reload`() = runTest {
        val account = database.insertAccountRow()
        val vm = viewModel()
        vm.awaitState { !it.isLoading }

        vm.setSelectedTab(2)
        hold(account, "VTI", shares = 1.0, cost = 1L)

        assertEquals(2, vm.awaitState { it.portfolio.holdings.isNotEmpty() }.selectedTab)
    }

    @Test
    fun `the rebalancing plan uses the stored targets (TODO 3_4)`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "BIG", shares = 3.0, cost = 1L, price = 1_000_00L)
        hold(account, "SMALL", shares = 1.0, cost = 1L, price = 1_000_00L)
        targets.setTarget("BIG", 6_000)
        targets.setTarget("SMALL", 4_000)

        val state = viewModel().awaitState { it.rebalance.isComplete }

        assertEquals(listOf(-600_00L, 600_00L), state.rebalance.rows.map { it.tradeCents })
    }

    @Test
    fun `setting a target from the view model stores it and updates the plan (TODO 3_4)`() = runTest {
        hold(database.insertAccountRow(), "VTI", shares = 2.0, cost = 1L, price = 50_00L)
        val vm = viewModel()
        vm.awaitState { it.rebalance.rows.isNotEmpty() }

        vm.setTarget("VTI", 10_000)

        val state = vm.awaitState { it.rebalance.isComplete }
        assertEquals(10_000, state.rebalance.rows.single().targetBasisPoints)
        assertEquals(mapOf("VTI" to 10_000), targets.observeTargets().first())

        vm.setTarget("VTI", null)
        assertTrue(vm.awaitState { !it.rebalance.hasTargets }.rebalance.rows.single().targetBasisPoints == null)
    }

    private fun deposit(accountId: Long, cents: Long) = transaction(database) {
        Transactions.insert {
            it[Transactions.accountId] = accountId.toInt()
            it[date] = 0L
            it[amount] = cents
            it[createdAt] = 0L
            it[updatedAt] = 0L
        }
    }

    @Test
    fun `the plan counts the investment accounts' uninvested cash (TODO 3_8)`() = runTest {
        val brokerage = database.insertAccountRow()
        hold(brokerage, "VTI", shares = 3.0, cost = 1L, price = 1_000_00L)
        deposit(brokerage, 1_000_00L)
        deposit(database.insertAccountRow("Checking", "CHECKING"), 5_000_00L)   // not investment cash
        targets.setTarget("VTI", 10_000)

        val state = viewModel().awaitState { it.rebalance.isComplete && it.rebalance.cashCents != 0L }

        assertEquals(1_000_00L, state.rebalance.cashCents)
        assertEquals(listOf(1_000_00L, -1_000_00L), state.rebalance.rows.map { it.tradeCents })
        assertTrue(state.rebalance.rows.last().isCash)
    }

    @Test
    fun `the stored minimum trade holds small trades (TODO 3_8)`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "BIG", shares = 3.0, cost = 1L, price = 1_000_00L)
        hold(account, "SMALL", shares = 1.0, cost = 1L, price = 1_000_00L)
        targets.setTarget("BIG", 6_000)
        targets.setTarget("SMALL", 4_000)
        val vm = viewModel()
        vm.awaitState { it.rebalance.isComplete }

        vm.setMinTrade(700_00L)

        val state = vm.awaitState { it.rebalance.minTradeCents == 700_00L }
        assertTrue(state.rebalance.rows.all { it.belowMinimum })
        assertEquals(700_00L, targets.observeMinTradeCents().first())
    }

    @Test
    fun `asset-class mode plans from the stored class targets and asset classes (TODO 3_8)`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "VTI", shares = 3.0, cost = 1L, price = 1_000_00L)
        hold(account, "BND", shares = 1.0, cost = 1L, price = 1_000_00L)
        targets.setTarget("VTI", 10_000)   // the symbol targets stay stored but unused in class mode
        val vm = viewModel()
        vm.awaitState { it.rebalance.isComplete }

        vm.setTargetMode(com.financeapp.domain.investments.TargetMode.ASSET_CLASS)
        vm.setAssetClass("BND", com.financeapp.domain.investments.AssetClass.BONDS)
        vm.setClassTarget(com.financeapp.domain.investments.AssetClass.STOCKS, 6_000)
        vm.setClassTarget(com.financeapp.domain.investments.AssetClass.BONDS, 4_000)

        val state = vm.awaitState {
            it.rebalance.mode == com.financeapp.domain.investments.TargetMode.ASSET_CLASS && it.rebalance.isComplete &&
                it.rebalance.rows.any { r -> r.symbol == "BND" && r.tradeCents == 600_00L }
        }
        assertEquals(-600_00L, state.rebalance.rows.single { it.symbol == "VTI" }.tradeCents)
        assertEquals(mapOf("VTI" to 10_000), targets.observeTargets().first())

        // Back to symbol mode: the per-symbol plan is as before.
        vm.setTargetMode(com.financeapp.domain.investments.TargetMode.SYMBOL)
        val symbol = vm.awaitState { it.rebalance.mode == com.financeapp.domain.investments.TargetMode.SYMBOL }
        assertEquals(listOf(1_000_00L, -1_000_00L), symbol.rebalance.rows.map { it.tradeCents })
    }
}
