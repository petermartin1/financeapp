package com.financeapp.ui.investments

import androidx.compose.ui.test.assertIsEnabled
import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.financeapp.db.schema.Transactions
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.After
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

/** InvestmentScreen driven through real view models, repositories (H2) and a mocked Yahoo. */
class InvestmentScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val env = InvestmentUiTestEnv()
    private val performanceVms = mutableListOf<PerformanceTabViewModel>()
    private var backPresses = 0

    @After
    fun tearDown() {
        performanceVms.forEach { it.onDispose() }
        env.close()
    }

    private fun show(investmentAccounts: Int? = null) {
        val vm = env.investmentViewModel()
        if (investmentAccounts != null) runBlocking {
            kotlinx.coroutines.withTimeout(UI_WAIT_MS) { vm.uiState.first { it.investmentAccounts.size == investmentAccounts } }
        }
        val perf = env.performanceViewModel().also { performanceVms += it }
        compose.setContent { MaterialTheme { InvestmentScreen(vm, perf, onBack = { backPresses++ }) } }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun waitFor(condition: suspend () -> Boolean) =
        compose.waitUntil(UI_WAIT_MS) { runBlocking { condition() } }

    private fun openMenuItem(item: String) {
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText(item).performClick()
    }

    @Test
    fun summaryShowsValueCostAndGainOfPricedHoldings() {
        env.purchase(env.account("Brokerage"), "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        show()

        waitForText("10.0000 shares @ $120.00")
        compose.onAllNodesWithText("$1,200.00").fetchSemanticsNodes().let { assertEquals(2, it.size) } // card + row
        compose.onNodeWithText("$1,000.00").assertExists()
        compose.onAllNodesWithText("$200.00 (20.00%)").fetchSemanticsNodes().let { assertEquals(2, it.size) }
        compose.onNodeWithText("Brokerage").assertExists()
    }

    // TODO 3.7
    @Test
    fun aShortSaleIsListedAsOwedAndItsTradesCanBeUndone() {
        val account = env.account("Brokerage")
        fun trade(id: String, day: Int, action: com.financeapp.domain.model.InvestmentAction, shares: Double, cents: Long) =
            com.financeapp.domain.model.ImportedInvestmentTransaction(id, kotlinx.datetime.LocalDate(2024, 1, day), action, "GME", null, shares, cents)
        runBlocking {
            env.investments.importInvestmentTransactions(
                account,
                listOf(
                    trade("S", 5, com.financeapp.domain.model.InvestmentAction.SELL_SHORT, 10.0, 500_00),
                    trade("C", 8, com.financeapp.domain.model.InvestmentAction.BUY_TO_COVER, 4.0, 160_00)
                )
            )
        }
        show(investmentAccounts = 1)

        waitForText("GME (sold short)")
        compose.onNodeWithText("6.0000 shares owed @ — · sold for $300.00").assertExists()
        compose.onNodeWithText(SHORT_NO_PRICE_NOTE).assertExists()
        compose.onNodeWithText("After $300.00 owed on short sales").assertExists()
        compose.onNodeWithText("Short trades").performClick()
        compose.onNodeWithText("Cost $160.00 · Gain or loss $40.00 · Brokerage").assertExists()
        compose.onAllNodesWithText("Undo")[0].performClick()
        compose.onNodeWithText("Undo Trade").performClick()
        waitFor { env.investments.getShortTrades().let { it.covers.isEmpty() && it.sales.single().shares == 10.0 } }
        waitForText("Sold for $500.00 · 10.0000 still owed · Brokerage")
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Undo Trade").performClick()
        waitFor { env.investments.getShortTrades().sales.isEmpty() }
    }

    @Test
    fun aLossShowsAMinusSign() {
        env.purchase(env.account(), "DOWN", shares = 4.0, cost = 400_00L, price = 75_00L)
        show()

        waitForText("4.0000 shares @ $75.00")
        compose.onAllNodesWithText("-$100.00 (-25.00%)").fetchSemanticsNodes().let { assertEquals(2, it.size) }
    }

    @Test
    fun anUnpricedHoldingShowsDashesAndStaysOutOfTheTotals() {
        val account = env.account()
        env.purchase(account, "PRICED", shares = 1.0, cost = 50_00L, price = 60_00L)
        env.purchase(account, "NEWCO", shares = 3.0, cost = 500_00L)
        show()

        waitForText("NEWCO")
        assertEquals(2, compose.onAllNodesWithText("—", useUnmergedTree = true).fetchSemanticsNodes().size) // value and gain
        compose.onAllNodesWithText("$60.00").fetchSemanticsNodes().let { assertEquals(2, it.size) } // total = priced only
        compose.onNodeWithText("$50.00").assertExists()
    }

    @Test
    fun anUnpricedHoldingDoesNotClaimAZeroPrice() {
        env.purchase(env.account(), "NEWCO", shares = 3.0, cost = 500_00L)
        show()

        waitForText("NEWCO")
        compose.onNodeWithText("3.0000 shares @ —").assertExists()
    }

    @Test
    fun aHoldingWithAnUnknownPurchaseDateIsCalledOut() {
        val account = env.account()
        env.legacyHolding(account, "OLD", shares = 3.0, cost = 300_00L)
        env.purchase(account, "NEW", shares = 1.0, cost = 100_00L)
        show()

        waitForText("NEW")
        waitForText(HOLDING_DATE_UNKNOWN_NOTE)
        assertEquals(1, compose.onAllNodesWithText(HOLDING_DATE_UNKNOWN_NOTE).fetchSemanticsNodes().size)
    }

    @Test
    fun noHoldingsShowsTheEmptyState() {
        show()

        waitForText("No holdings yet. Tap + to add one.")
    }

    @Test
    fun addingAHoldingStoresItAndListsIt() {
        env.account("Brokerage")
        show(investmentAccounts = 1) // the add dialog needs the account loaded
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Add Holding").performClick()
        compose.onNodeWithText("Symbol *").performTextInput("vti")
        compose.onNodeWithText("Symbol *").assert(hasText("VTI"))
        compose.onNodeWithText("Name").performTextInput("Total Market")
        compose.onNodeWithText("Shares *").performTextInput("1.5")
        compose.onNodeWithText("Total Cost Basis *").performTextInput("1,234.56")
        compose.onNodeWithText("Add").performClick()

        waitFor { env.investments.getAllHoldings().isNotEmpty() }
        val stored = runBlocking { env.investments.getAllHoldings().single() }
        assertEquals("VTI", stored.symbol)
        assertEquals("Total Market", stored.name)
        assertEquals(1.5, stored.shares, 1e-9)
        assertEquals(1_234_56L, stored.costBasis)
        waitForText("Total Market")
    }

    private fun cashAmounts(accountId: Long): List<Long> = transaction(env.database) {
        Transactions.selectAll().where { Transactions.accountId eq accountId.toInt() }.map { it[Transactions.amount] }
    }

    @Test
    fun anAddedHoldingIsPaidFromTheAccountsCashByDefault() {
        val account = env.account("Brokerage")
        show(investmentAccounts = 1) // the add dialog needs the account loaded
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Add Holding").performClick()
        compose.onNodeWithText("Symbol *").performTextInput("VTI")
        compose.onNodeWithText("Shares *").performTextInput("40")
        compose.onNodeWithText("Total Cost Basis *").performTextInput("10,000")
        compose.onNodeWithText("Paid from this account's cash").assertIsOn()
        compose.onNodeWithText("Add").performClick()

        waitFor { cashAmounts(account).isNotEmpty() }
        assertEquals(listOf(-10_000_00L), cashAmounts(account))
    }

    @Test
    fun aPositionAlreadyHeldCanBeAddedWithoutTouchingCash() {
        val account = env.account("Brokerage")
        show(investmentAccounts = 1) // the add dialog needs the account loaded
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Add Holding").performClick()
        compose.onNodeWithText("Symbol *").performTextInput("VTI")
        compose.onNodeWithText("Shares *").performTextInput("40")
        compose.onNodeWithText("Total Cost Basis *").performTextInput("10,000")
        compose.onNodeWithText("Paid from this account's cash").performClick()
        compose.onNodeWithText("Add").performClick()

        waitFor { env.investments.getAllHoldings().isNotEmpty() }
        assertEquals(emptyList(), cashAmounts(account))
    }

    @Test
    fun addIsDisabledForInvalidSharesOrCost() {
        env.account()
        show(investmentAccounts = 1) // the add dialog needs the account loaded
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Add Holding").performClick()
        compose.onNodeWithText("Symbol *").performTextInput("VTI")
        compose.onNodeWithText("Shares *").performTextInput("abc")
        compose.onNodeWithText("Total Cost Basis *").performTextInput("100")
        compose.onNodeWithText("Add").assertIsNotEnabled()

        compose.onNodeWithText("abc").performTextReplacement("2")
        compose.onNodeWithText("100").performTextReplacement("-1")
        compose.onNodeWithText("Add").assertIsNotEnabled()
        // Gifted shares can have cost nothing.
        compose.onNodeWithText("-1").performTextReplacement("0")
        compose.onNodeWithText("Add").assertIsEnabled()
    }

    @Test
    fun addingRequiresAnInvestmentAccount() {
        env.account("Checking", type = "CHECKING")
        show()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Add Holding").performClick()

        compose.onNodeWithText("No investment accounts found. Create an investment account first.").assertExists()
        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun theHoldingGoesIntoTheChosenAccount() {
        env.account("IRA") // listed first (accounts sort by name), so it is the default
        val taxable = env.account("Taxable")
        show(investmentAccounts = 2)

        compose.onNodeWithContentDescription("Add Holding").performClick()
        compose.onNodeWithText("IRA").performClick()      // open the account menu
        compose.onNodeWithText("Taxable").performClick()  // choose the other account
        compose.onNodeWithText("Symbol *").performTextInput("BND")
        compose.onNodeWithText("Shares *").performTextInput("1")
        compose.onNodeWithText("Total Cost Basis *").performTextInput("70")
        compose.onNodeWithText("Add").performClick()

        waitFor { env.investments.getAllHoldings().isNotEmpty() }
        assertEquals(taxable, runBlocking { env.investments.getAllHoldings().single().accountId })
    }

    @Test
    fun editingShowsTotalsAndSavesTheName() {
        val id = env.purchase(env.account(), "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L, name = "Old name")
        show()
        waitForText("Old name")

        openMenuItem("Edit")
        compose.onNodeWithText("Edit VTI").assertExists()
        compose.onNodeWithText("Total Shares: 10.0000").assertExists()
        compose.onNodeWithText("Total Cost Basis: $1,000.00").assertExists()
        compose.onNodeWithText("Name").performTextReplacement("Vanguard Total")
        compose.onNodeWithText("Save").performClick()

        waitFor { env.investments.getHoldingById(id)?.name == "Vanguard Total" }
        assertEquals(1_000_00L, runBlocking { env.investments.getHoldingById(id)!!.costBasis })
    }

    @Test
    fun deletingAHoldingRemovesItAndItsLots() {
        env.purchase(env.account(), "VTI", shares = 1.0, cost = 100_00L, price = 100_00L)
        show()
        waitForText("VTI")

        openMenuItem("Edit")
        compose.onNodeWithText("Delete Holding").performClick()
        compose.onNodeWithText("Delete VTI?").assertExists()
        assertEquals(1, runBlocking { env.investments.getAllHoldings().size }, "asks first")
        compose.onNodeWithText("Delete").performClick()

        waitFor { env.investments.getAllHoldings().isEmpty() }
        waitForText("No holdings yet. Tap + to add one.")
    }

    @Test
    fun updatingThePriceRevaluesTheHolding() {
        env.purchase(env.account(), "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        show()
        waitForText("VTI")

        openMenuItem("Update Price")
        compose.onNodeWithText("Update Price: VTI").assertExists()
        compose.onNodeWithText("120.00").performTextReplacement("130.50")
        compose.onNodeWithText("Update").performClick()

        waitFor { env.investments.getLatestPrice("VTI")?.price == 130_50L }
        waitForText("10.0000 shares @ $130.50")
        compose.onAllNodesWithText("$1,305.00").fetchSemanticsNodes().let { assertEquals(2, it.size) }
    }

    @Test
    fun anInvalidPriceCannotBeSaved() {
        env.purchase(env.account(), "VTI", shares = 1.0, cost = 1_00L, price = 1_00L)
        show()
        waitForText("VTI")

        openMenuItem("Update Price")
        compose.onNodeWithText("1.00").performTextReplacement("-5")

        compose.onNodeWithText("Update").assertIsNotEnabled()
    }

    @Test
    fun aPriceSetByHandIsMarkedManualAndKeptThroughRefreshesUntilQuotesAreUsedAgain() {
        env.purchase(env.account(), "VTI", shares = 2.0, cost = 100_00L, price = 50_00L)
        env.quotes["VTI"] = "61.25"
        show()
        waitForText("2.0000 shares @ $50.00")
        compose.onNodeWithText("Manual price").assertDoesNotExist()

        openMenuItem("Update Price")
        compose.onNodeWithText("50.00").performTextReplacement("55.00")
        compose.onNodeWithText("Update").performClick()
        waitForText("Manual price")
        waitForText("2.0000 shares @ $55.00")

        compose.onNodeWithContentDescription("Refresh Prices").performClick()
        waitFor { !env.refreshService.isRefreshing.value && env.refreshService.lastRefreshTime.value != null }
        compose.waitForIdle()
        compose.onNodeWithText("2.0000 shares @ $55.00").assertExists()
        compose.onNodeWithText("Manual price").assertExists()

        openMenuItem("Use quotes again")
        waitForText("2.0000 shares @ $61.25")
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Manual price").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun useQuotesAgainIsOfferedOnlyForAManuallyPricedHolding() {
        env.purchase(env.account(), "VTI", shares = 2.0, cost = 100_00L, price = 50_00L)
        show()
        waitForText("VTI")

        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Update Price").assertExists()
        compose.onNodeWithText("Use quotes again").assertDoesNotExist()
    }

    @Test
    fun lotsCanBeAddedFromTheEditDialog() {
        val account = env.account()
        val id = env.purchase(account, "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        show()
        waitForText("VTI")

        openMenuItem("Edit")
        compose.onNodeWithText("Manage Lots").performClick()
        compose.onNodeWithText("Lots · VTI").assertExists()
        waitForText("+$200.00 +20.00%") // the existing lot valued at the current price
        compose.onNodeWithText("Add Lot").performClick()
        compose.onNodeWithText("Shares *").performTextInput("2")
        compose.onNodeWithText("Cost Basis *").performTextInput("300")
        compose.onNodeWithText("Save").performClick()

        waitFor { env.investments.getHoldingById(id)?.costBasis == 1_300_00L }
        assertEquals(12.0, runBlocking { env.investments.getHoldingById(id)!!.shares }, 1e-9)
        assertEquals(listOf(-300_00L), cashAmounts(account)) // paid from cash by default (TODO 0.4)
        waitForText("-$60.00 -20.00%") // 2 x $120 = $240 against $300
    }

    @Test
    fun sharesCanBeSoldFromTheLotsDialog() {
        val account = env.account()
        val id = env.purchase(account, "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        show()
        waitForText("VTI")

        openMenuItem("Edit")
        compose.onNodeWithText("Manage Lots").performClick()
        waitForText("+$200.00 +20.00%")
        compose.onNodeWithText("Sell Shares").performClick()
        compose.onNodeWithText("Shares Sold *").performTextInput("4")
        compose.onNodeWithText("Proceeds after fees *").performTextInput("500")
        compose.onNodeWithText("Record Sale").performClick()

        waitFor { env.investments.getHoldingById(id)?.shares == 6.0 }
        assertEquals(600_00L, runBlocking { env.investments.getHoldingById(id)!!.costBasis })
        assertEquals(listOf(500_00L), cashAmounts(account)) // proceeds deposited by default (TODO 3.1)
        waitForText("+$100.00") // the recorded sale: $500 for $400 of cost
        assertEquals(100_00L, runBlocking { env.investments.getAllSales().single().gainLoss })
    }

    /** TODO 3.6: the lot's flag is what a sale from it starts with. */
    @Test
    fun aLotCanBeMarkedAsReportedToTheIrsAndSalesStartWithThat() {
        val id = env.purchase(env.account(), "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        show()
        waitForText("VTI")

        openMenuItem("Edit")
        compose.onNodeWithText("Manage Lots").performClick()
        waitForText("+$200.00 +20.00%")
        compose.onNodeWithText("Basis reported to the IRS").performClick()
        waitFor { env.investments.getLots(id).first().single().covered }

        compose.onNodeWithText("Sell Shares").performClick()
        compose.onNodeWithText("Shares Sold *").performTextInput("4")
        compose.onNodeWithText("Proceeds after fees *").performTextInput("500")
        compose.onNodeWithText("Record Sale").performClick()
        waitFor { env.investments.getAllSales().size == 1 }
        assertEquals(true, runBlocking { env.investments.getAllSales().single().covered })
    }

    @Test
    fun lotsCanBeDeletedFromTheLotsDialog() {
        val id = env.purchase(env.account(), "VTI", shares = 10.0, cost = 1_000_00L, price = 120_00L)
        show()
        waitForText("VTI")

        openMenuItem("Edit")
        compose.onNodeWithText("Manage Lots").performClick()
        waitForText("+$200.00 +20.00%")
        compose.onNodeWithContentDescription("Delete lot").performClick()
        compose.onNodeWithText("Delete").performClick()

        waitFor { env.investments.getLots(id).first().isEmpty() }
        assertEquals(0L, runBlocking { env.investments.getHoldingById(id)!!.costBasis })
    }

    @Test
    fun allocationTabShowsEachHoldingsShare() {
        val account = env.account()
        env.purchase(account, "SMALL", shares = 1.0, cost = 1L, price = 1_000_00L)
        env.purchase(account, "BIG", shares = 3.0, cost = 1L, price = 1_000_00L)
        show()
        waitForText("BIG")

        compose.onNodeWithText("Allocation").performClick()

        waitForText("75.0%")
        compose.onNodeWithText("25.0%").assertExists()
        compose.onNodeWithText("$3,000.00").assertExists()
    }

    @Test
    fun settingTargetsOnTheAllocationTabSuggestsRebalancingTrades() {
        val account = env.account()
        env.purchase(account, "SMALL", shares = 1.0, cost = 1L, price = 1_000_00L)
        env.purchase(account, "BIG", shares = 3.0, cost = 1L, price = 1_000_00L)
        show()
        waitForText("BIG")
        compose.onNodeWithText("Allocation").performClick()
        setTarget("BIG", "60")
        scrollTo(hasText("Targets add up to 60.00%. Make them total 100% to see trades."))

        setTarget("SMALL", "40")

        scrollTo(hasText("Sell $600.00"))
        compose.onNodeWithText("Sell $600.00").assertExists()
        scrollTo(hasText("Buy $600.00"))
        compose.onNodeWithText("Buy $600.00").assertExists()
        assertEquals(mapOf("BIG" to 6_000, "SMALL" to 4_000), runBlocking { env.targets.observeTargets().first() })

        // Clearing a target takes the plan back to incomplete.
        scrollTo(hasContentDescription("Set target for SMALL"))
        compose.onNodeWithContentDescription("Set target for SMALL").performClick()
        compose.onNodeWithText("Clear Target").performClick()
        waitFor { env.targets.observeTargets().first() == mapOf("BIG" to 6_000) }
    }

    @Test
    fun allocationTabCountsUninvestedCashAndHoldsTradesUnderTheMinimum() {
        val account = env.account()
        env.purchase(account, "VTI", shares = 3.0, cost = 1L, price = 1_000_00L)
        env.deposit(account, 1_000_00L)
        runBlocking { env.targets.setTarget("VTI", 10_000) }
        show()
        waitForText("VTI")
        compose.onNodeWithText("Allocation").performClick()

        // $1,000 of cash beside $3,000 of VTI targeted at 100%: invest the cash in VTI.
        scrollTo(hasText("Buy $1,000.00"))
        scrollTo(hasText("Invest $1,000.00"))
        compose.onNodeWithText("Percentages include $1,000.00 of uninvested cash in the investment accounts.").assertExists()

        // A $1,500 minimum holds the buy, so the cash stays.
        scrollTo(hasContentDescription("Set minimum trade"))
        compose.onNodeWithContentDescription("Set minimum trade").performClick()
        compose.onNodeWithText("Minimum trade amount").performTextInput("1500")
        compose.onNodeWithText("Save").performClick()

        scrollTo(hasText("Hold"))
        scrollTo(hasText("No change"))
        compose.onNodeWithText("Minimum trade: $1,500.00").assertExists()
        assertEquals(1_500_00L, runBlocking { env.targets.observeMinTradeCents().first() })

        // Cash takes a target of its own.
        setTarget("Cash", "10")
        waitFor { env.targets.observeTargets().first()[com.financeapp.domain.investments.Rebalancing.CASH_KEY] == 1_000 }
    }

    @Test
    fun assetClassTargetsSuggestTradesPerClass() {
        val account = env.account()
        env.purchase(account, "VTI", shares = 3.0, cost = 1L, price = 1_000_00L)
        env.purchase(account, "BND", shares = 1.0, cost = 1L, price = 1_000_00L)
        show()
        waitForText("VTI")
        compose.onNodeWithText("Allocation").performClick()

        scrollTo(hasText("By asset class"))
        compose.onNodeWithText("By asset class").performClick()
        waitFor { env.targets.observeTargetMode().first() == com.financeapp.domain.investments.TargetMode.ASSET_CLASS }
        scrollTo(hasText("Within a class, trades are split across its holdings in proportion to their current value."))

        // BND is a bond fund; VTI keeps the default, Stocks.
        scrollTo(hasContentDescription("Set asset class for BND"))
        compose.onNodeWithContentDescription("Set asset class for BND").performClick()
        compose.onNodeWithTag(assetClassOptionTag(com.financeapp.domain.investments.AssetClass.BONDS)).performClick()
        compose.onNodeWithText("Save").performClick()
        waitFor { env.targets.observeAssetClasses().first() == mapOf("BND" to com.financeapp.domain.investments.AssetClass.BONDS) }

        setTarget("Stocks", "60")
        scrollTo(hasText("Targets add up to 60.00%. Make them total 100% to see trades."))
        setTarget("Bonds", "40")
        waitFor {
            env.targets.observeClassTargets().first() == mapOf(
                com.financeapp.domain.investments.AssetClass.STOCKS to 6_000,
                com.financeapp.domain.investments.AssetClass.BONDS to 4_000
            )
        }

        // $4,000 at 75/25: sell $600 of stocks (all VTI), buy $600 of bonds (all BND).
        scrollTo(hasText("Sell $600.00"))
        scrollTo(hasText("Buy $600.00"))
        assertEquals(emptyMap(), runBlocking { env.targets.observeTargets().first() })

        // Back to per-symbol targets.
        scrollTo(hasText("By symbol"))
        compose.onNodeWithText("By symbol").performClick()
        waitFor { env.targets.observeTargetMode().first() == com.financeapp.domain.investments.TargetMode.SYMBOL }
        scrollTo(hasContentDescription("Set target for VTI"))
    }

    private fun scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onNodeWithTag(ALLOCATION_LIST_TAG).performScrollToNode(matcher) }.isSuccess
        }
    }

    private fun setTarget(symbol: String, percent: String) {
        scrollTo(hasContentDescription("Set target for $symbol"))
        compose.onNodeWithContentDescription("Set target for $symbol").performClick()
        compose.onNodeWithText("Target %").performTextInput(percent)
        compose.onNodeWithText("Save").performClick()
    }

    @Test
    fun allocationTabWithoutPricedHoldingsSaysSo() {
        env.purchase(env.account(), "NEWCO", shares = 1.0, cost = 1L)
        show()
        waitForText("NEWCO")

        compose.onNodeWithText("Allocation").performClick()

        waitForText("No holdings to display")
    }

    @Test
    fun performanceTabShowsThePortfolioSummary() {
        env.purchase(env.account(), "VTI", shares = 2.0, cost = 100_00L, price = 75_00L)
        show()
        waitForText("VTI")

        compose.onNodeWithText("Performance").performClick()

        waitForText("Portfolio Summary")
    }

    @Test
    fun refreshingPricesPullsNewQuotes() {
        env.purchase(env.account(), "VTI", shares = 2.0, cost = 100_00L)
        env.quotes["VTI"] = "61.25"
        show()
        waitForText("VTI")

        compose.onNodeWithContentDescription("Refresh Prices").performClick()

        waitForText("2.0000 shares @ $61.25")
        compose.onAllNodesWithText("$122.50").fetchSemanticsNodes().let { assertEquals(2, it.size) }
    }

    @Test
    fun backNavigates() {
        show()

        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backPresses)
    }
}
