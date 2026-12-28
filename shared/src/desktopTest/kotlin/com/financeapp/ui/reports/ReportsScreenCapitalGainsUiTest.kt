package com.financeapp.ui.reports

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.financeapp.SaveOutcome
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.UI_WAIT_MS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TODO 3.2: the Capital Gains tab of ReportsScreen over the real view model and an in-memory database. */
class ReportsScreenCapitalGainsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var investments: InvestmentRepositoryImpl
    private var viewModel: ReportsViewModel? = null
    private val today = LocalDate(2026, 6, 10)
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        investments = InvestmentRepositoryImpl(database, dispatcher)
    }

    @After
    fun teardown() {
        viewModel?.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun waitForText(text: String, substring: Boolean = false) {
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `the capital gains tab shows short- and long-term gains per sale and exports them as CSV`() {
        runBlocking {
            val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
            val holding = investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2024, 1, 2).toStoredMillis(), null, null
            )
            investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 2_500_00, LocalDate(2026, 1, 5).toStoredMillis(), null, null
            )
            // 15 shares for $3,000 (proceeds split by shares): all of the 2024 lot (long-term,
            // 2,000 - 1,000) and half of the 2026 lot (short-term, 1,000 - 1,250).
            investments.sellShares(holding, 15.0, 3_000_00, LocalDate(2026, 6, 1).toStoredMillis())
        }
        var saved: Pair<String, String>? = null
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent {
            MaterialTheme {
                ReportsScreen(viewModel = vm, onBack = {}, onSaveFile = { content, name ->
                    saved = content to name
                    SaveOutcome.SAVED
                })
            }
        }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Net realized gain or loss")
        compose.onNodeWithText("Tax year 2026").assertExists()
        assertTrue(compose.onAllNodesWithText("$1,000.00").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("-$250.00").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("$750.00").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Bought 2024-01-02 · Sold 2026-06-01 · Long-term · Brokerage").assertExists()
        compose.onNodeWithText("Bought 2026-01-05 · Sold 2026-06-01 · Short-term · Brokerage").assertExists()

        compose.onNodeWithText("Export CSV").performClick()
        waitForText("Saved capital-gains-", substring = true)
        assertEquals("capital-gains-2026-05-10-to-2026-06-10.csv", saved?.second)
        assertTrue(saved!!.first.contains("2026,Long-term,VTI,Brokerage,10,2024-01-02,2026-06-01,2000.00,1000.00,1000.00"))
    }

    @Test
    fun `the capital gains tab explains how to record a sale when there are none`() {
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }
        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("No sales in this period", substring = true)
    }

    // TODO 3.7

    @Test
    fun `a covered short sale is listed even when nothing else was sold, and its box can be changed`() {
        val day = LocalDate(2026, 6, 1)
        runBlocking {
            val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
            fun trade(id: String, action: com.financeapp.domain.model.InvestmentAction, cents: Long, date: LocalDate) =
                com.financeapp.domain.model.ImportedInvestmentTransaction(id, date, action, "GME", null, 10.0, cents)
            investments.importInvestmentTransactions(
                brokerage,
                listOf(
                    trade("S", com.financeapp.domain.model.InvestmentAction.SELL_SHORT, 500_00, LocalDate(2026, 5, 20)),
                    trade("C", com.financeapp.domain.model.InvestmentAction.BUY_TO_COVER, 400_00, day)
                )
            )
        }
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Sold short 2026-05-20 · Covered 2026-06-01 · Short-term · Brokerage")
        compose.onNodeWithText("Form 8949 box B").assertExists()
        compose.onNodeWithText("Basis reported to the IRS").performClick()
        waitForText("Form 8949 box A")
    }

    // TODO 0.44b

    @Test
    fun `a sale from a lot whose purchase date is unknown is warned about`() {
        runBlocking {
            val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
            val legacy = investments.insertHolding(
                com.financeapp.domain.model.Holding(accountId = brokerage, symbol = "OLD", name = null, shares = 10.0, costBasis = 1_000_00)
            )
            val lot = investments.getLots(legacy).first().single()
            investments.updateHoldingLot(lot.copy(acquiredDate = LocalDate(2026, 1, 2).toStoredMillis()))
            investments.sellShares(legacy, 4.0, 600_00, LocalDate(2026, 6, 1).toStoredMillis())
            val known = investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2024, 1, 2).toStoredMillis(), null, null
            )
            investments.sellShares(known, 1.0, 150_00, LocalDate(2026, 6, 1).toStoredMillis())
        }
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Net realized gain or loss")
        compose.onNodeWithText(
            "1 sale came from a lot whose purchase date is unknown, so whether it is short- or long-term may be wrong. " +
                "Enter the real date in the holding's Manage Lots; if the sale used up the lot, undo the sale, enter the date, then record the sale again."
        ).assertExists()
        assertEquals(1, compose.onAllNodesWithText("Purchase date unknown: short- or long-term may be wrong").fetchSemanticsNodes().size)
    }

    @Test
    fun `a report with only known purchase dates shows no unknown-date warning`() {
        runBlocking {
            val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
            val known = investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2024, 1, 2).toStoredMillis(), null, null
            )
            investments.sellShares(known, 1.0, 150_00, LocalDate(2026, 6, 1).toStoredMillis())
        }
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Net realized gain or loss")
        assertEquals(0, compose.onAllNodesWithText("purchase date is unknown", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Purchase date unknown", substring = true).fetchSemanticsNodes().size)
    }

    // TODO 3.6

    @Test
    fun `two funds can be declared identical, which makes a loss a wash sale, and the group removed again`() {
        runBlocking {
            val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
            val voo = investments.addHoldingPurchase(
                brokerage, "VOO", null, 10.0, 1_000_00, LocalDate(2026, 1, 2).toStoredMillis(), null, null
            )
            investments.sellShares(voo, 10.0, 800_00, LocalDate(2026, 5, 15).toStoredMillis())
            investments.addHoldingPurchase(brokerage, "IVV", null, 10.0, 700_00, LocalDate(2026, 5, 20).toStoredMillis(), null, null)
        }
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Net realized gain or loss")
        assertEquals(0, compose.onAllNodesWithText("Wash sale", substring = true).fetchSemanticsNodes().size)

        compose.onNodeWithText("Identical Symbols").performClick()
        compose.onNodeWithText("Treat as Identical").assertIsNotEnabled()
        compose.onNodeWithText("IVV").performClick()
        compose.onNodeWithText("Treat as Identical").assertIsNotEnabled()
        compose.onNodeWithText("VOO").performClick()
        compose.onNodeWithText("Treat as Identical").performClick()
        waitForText("IVV, VOO")
        compose.onNodeWithText("Done").performClick()
        waitForText("Treated as identical for wash sales: IVV, VOO")
        waitForText("Wash sale (W): $200.00 loss disallowed, added to the basis of 10.0000 IVV shares bought 2026-05-20")

        compose.onNodeWithText("Identical Symbols").performClick()
        compose.onNodeWithText("Remove").performClick()
        waitForText("Treat as Identical")
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Wash sale (W)", substring = true).fetchSemanticsNodes().isEmpty() }
        assertEquals(emptyList(), runBlocking { investments.getIdenticalSymbolGroups() })
    }

    @Test
    fun `a wash sale shows its disallowed loss, a sale can be marked covered, and TXF is exported`() {
        runBlocking {
            val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
            val holding = investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2026, 1, 2).toStoredMillis(), null, null
            )
            investments.sellShares(holding, 10.0, 800_00, LocalDate(2026, 5, 15).toStoredMillis())
            investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 700_00, LocalDate(2026, 5, 20).toStoredMillis(), null, null
            )
        }
        var saved: Pair<String, String>? = null
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent {
            MaterialTheme {
                ReportsScreen(viewModel = vm, onBack = {}, onSaveFile = { content, name ->
                    saved = content to name
                    SaveOutcome.SAVED
                })
            }
        }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Net realized gain or loss")
        compose.onNodeWithText("Wash sale (W): $200.00 loss disallowed, added to the basis of 10.0000 shares bought 2026-05-20").assertExists()
        compose.onNodeWithText("Wash-sale losses disallowed").assertExists()
        compose.onNodeWithText("Form 8949 box B").assertExists()

        compose.onNodeWithText("Basis reported to the IRS").performClick()
        waitForText("Form 8949 box A")
        assertEquals(listOf(true), runBlocking { investments.getAllSales().map { it.covered } })

        // No Form 1099-B: box C, and the basis can't have been reported on it.
        compose.onNodeWithText("No Form 1099-B").performClick()
        waitForText("Form 8949 box C")
        assertEquals(listOf(false to true), runBlocking { investments.getAllSales().map { it.covered to it.noForm1099B } })
        compose.onNodeWithText("Basis reported to the IRS").performClick()
        waitForText("Form 8949 box A")

        compose.onNodeWithText("Export TXF").performClick()
        waitForText("Saved capital-gains-", substring = true)
        assertEquals("capital-gains-2026-05-10-to-2026-06-10.txf", saved?.second)
        assertTrue(saved!!.first.contains("TD\r\nN321\r\nC1\r\nL1\r\nP10 VTI\r\nD01/02/2026\r\nD05/15/2026\r\n$1000.00\r\n$800.00\r\n$200.00\r\n^"))
    }

    // TODO 3.6: tax-advantaged (IRA/401k) accounts

    private suspend fun insertAccount(name: String, taxAdvantaged: Boolean = false) = accounts.insertAccount(
        TestDataFactory.createTestAccount(name = name, type = com.financeapp.domain.model.AccountType.INVESTMENT)
            .copy(isTaxAdvantaged = taxAdvantaged)
    )

    @Test
    fun `a loss bought back in an IRA shows as disallowed for good`() {
        runBlocking {
            val brokerage = insertAccount("Brokerage")
            val ira = insertAccount("Roth IRA", taxAdvantaged = true)
            val holding = investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2026, 1, 2).toStoredMillis(), null, null
            )
            investments.sellShares(holding, 10.0, 800_00, LocalDate(2026, 5, 15).toStoredMillis())
            investments.addHoldingPurchase(ira, "VTI", null, 10.0, 700_00, LocalDate(2026, 5, 20).toStoredMillis(), null, null)
        }
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("Net realized gain or loss")
        compose.onNodeWithText(
            "Wash sale (W): $200.00 loss disallowed for good: bought back in a tax-advantaged account (10.0000 shares bought 2026-05-20)"
        ).assertExists()
        compose.onNodeWithText("Disallowed for good (bought back in an IRA/401k)").assertExists()
    }

    @Test
    fun `sales in an IRA are left out of the report with a note`() {
        runBlocking {
            val ira = insertAccount("Roth IRA", taxAdvantaged = true)
            val holding = investments.addHoldingPurchase(
                ira, "VTI", null, 10.0, 1_000_00, LocalDate(2026, 1, 2).toStoredMillis(), null, null
            )
            investments.sellShares(holding, 5.0, 900_00, LocalDate(2026, 5, 15).toStoredMillis())
        }
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }

        compose.onNodeWithText("Capital Gains").performClick()
        waitForText("No sales in this period.", substring = true)
        compose.onNodeWithText(
            "1 sale in a tax-advantaged account (IRA/401k) isn't listed: it isn't taxable.", substring = true
        ).assertExists()
    }
}
