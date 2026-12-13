package com.financeapp.ui.reports

import com.financeapp.SaveOutcome
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.Form8949Box
import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.ReportPeriod
import com.financeapp.domain.model.ReportType
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** TODO 3.2: the Capital Gains report in [ReportsViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelCapitalGainsTest {
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var investments: InvestmentRepositoryImpl
    private var viewModel: ReportsViewModel? = null
    private val dispatcher = StandardTestDispatcher()
    private val today = LocalDate(2026, 12, 12)

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        investments = InvestmentRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        viewModel?.cleanup()
        dispatcher.scheduler.advanceUntilIdle()
        database.clearAllTables()
        Dispatchers.resetMain()
    }

    private fun newViewModel() =
        ReportsViewModel(transactions, accounts, categories, tags, investments, today = { today }).also { viewModel = it }

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    /** A VTI holding in "Brokerage" with an old lot (2023) and a recent one (Feb 2025). */
    private suspend fun brokerageHolding(): Long {
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        val holding = investments.addHoldingPurchase(
            brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2023, 1, 10).toStoredMillis(), null, null
        )
        investments.addHoldingPurchase(
            brokerage, "VTI", null, 10.0, 1_500_00, LocalDate(2025, 2, 1).toStoredMillis(), null, null
        )
        return holding
    }

    @Test
    fun `last year's capital gains split a FIFO sale into long- and short-term lots`() = runTest(dispatcher, timeout = 10.seconds) {
        val holding = brokerageHolding()
        // 15 shares for $3,000: all of the 2023 lot (long-term) and half of the 2025 lot (short-term).
        investments.sellShares(holding, 15.0, 3_000_00, LocalDate(2025, 6, 1).toStoredMillis())
        investments.sellShares(holding, 1.0, 200_00, LocalDate(2026, 3, 1).toStoredMillis()) // this year: outside

        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        val report = vm.uiState.value.capitalGainsReport
        assertEquals(ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)), report.range)
        assertEquals(listOf(2025), report.years.map { it.year })
        val sales = report.years.single().sales
        assertEquals(listOf(GainTerm.LONG, GainTerm.SHORT), sales.map { it.term })
        assertEquals(listOf("Brokerage", "Brokerage"), sales.map { it.accountName })
        assertEquals(1_000_00L, report.longTermGain)   // 2,000 - 1,000
        assertEquals(250_00L, report.shortTermGain)    // 1,000 - 750
        assertEquals(1_250_00L, report.totalGain)
        assertTrue(!vm.uiState.value.isLoading)
    }

    @Test
    fun `a sale recorded while the report is open shows up`() = runTest(dispatcher, timeout = 10.seconds) {
        val holding = brokerageHolding()
        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.ALL_TIME)
        settle()
        assertTrue(vm.uiState.value.capitalGainsReport.years.isEmpty())

        investments.sellShares(holding, 5.0, 900_00, LocalDate(2026, 1, 5).toStoredMillis())
        settle()

        assertEquals(400_00L, vm.uiState.value.capitalGainsReport.longTermGain)
    }

    @Test
    fun `without investments the report is empty`() = runTest(dispatcher, timeout = 10.seconds) {
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModel = it }
        vm.setReportType(ReportType.CAPITAL_GAINS)
        settle()
        assertTrue(vm.uiState.value.capitalGainsReport.years.isEmpty())
        assertTrue(!vm.uiState.value.isLoading)
    }

    @Test
    fun `exporting saves the CSV under the year's file name and reports the outcome`() = runTest(dispatcher, timeout = 10.seconds) {
        val holding = brokerageHolding()
        investments.sellShares(holding, 15.0, 3_000_00, LocalDate(2025, 6, 1).toStoredMillis())
        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        var saved: Pair<String, String>? = null
        vm.exportCapitalGains { content, name -> saved = content to name; SaveOutcome.SAVED }

        assertEquals("capital-gains-2025.csv", saved?.second)
        assertTrue(saved!!.first.contains("2025,Long-term,VTI,Brokerage,10,2023-01-10,2025-06-01,2000.00,1000.00,1000.00,E,,"))
        assertEquals("Saved capital-gains-2025.csv", vm.uiState.value.exportMessage)

        vm.exportCapitalGains { _, _ -> SaveOutcome.FAILED }
        assertEquals("Couldn't save the capital gains report.", vm.uiState.value.exportMessage)

        // Another tab doesn't show this tab's export result.
        vm.setReportType(ReportType.TAX_SUMMARY)
        assertNull(vm.uiState.value.exportMessage)
    }

    // TODO 3.6

    @Test
    fun `a loss bought back within 30 days in another account is a wash sale`() = runTest(dispatcher, timeout = 10.seconds) {
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        val joint = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Joint"))
        val holding = investments.addHoldingPurchase(
            brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2025, 1, 2).toStoredMillis(), null, null
        )
        investments.sellShares(holding, 10.0, 800_00, LocalDate(2025, 3, 1).toStoredMillis())
        investments.addHoldingPurchase(joint, "VTI", null, 10.0, 700_00, LocalDate(2025, 3, 10).toStoredMillis(), null, null)

        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        val gain = vm.uiState.value.capitalGainsReport.years.single().sales.single()
        assertEquals(200_00L, gain.washSaleDisallowed)
        assertEquals("W", gain.code)
        assertEquals(0L, gain.gainLoss)
        assertEquals(200_00L, vm.uiState.value.capitalGainsReport.washSaleDisallowed)
    }

    @Test
    fun `the shares kept from the lot that was sold are not a replacement`() = runTest(dispatcher, timeout = 10.seconds) {
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        val holding = investments.addHoldingPurchase(
            brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2025, 1, 2).toStoredMillis(), null, null
        )
        investments.sellShares(holding, 5.0, 400_00, LocalDate(2025, 1, 20).toStoredMillis())

        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        val gain = vm.uiState.value.capitalGainsReport.years.single().sales.single()
        assertEquals(0L, gain.washSaleDisallowed)
        assertEquals(-100_00L, gain.gainLoss)
    }

    @Test
    fun `a sale starts as basis not reported and can be marked covered`() = runTest(dispatcher, timeout = 10.seconds) {
        val holding = brokerageHolding()
        investments.sellShares(holding, 15.0, 3_000_00, LocalDate(2025, 6, 1).toStoredMillis())
        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()
        val sales = vm.uiState.value.capitalGainsReport.years.single().sales
        assertEquals(listOf(Form8949Box.E, Form8949Box.B), sales.map { it.box })

        vm.setSaleCovered(sales[1].sale.id, true)
        settle()

        assertEquals(
            listOf(Form8949Box.E, Form8949Box.A),
            vm.uiState.value.capitalGainsReport.years.single().sales.map { it.box }
        )
        assertEquals(listOf(false, true), investments.getAllSales().map { it.covered })
    }

    @Test
    fun `exporting TXF saves one tax year's sales for tax software`() = runTest(dispatcher, timeout = 10.seconds) {
        val holding = brokerageHolding()
        investments.sellShares(holding, 15.0, 3_000_00, LocalDate(2025, 6, 1).toStoredMillis())
        investments.sellShares(holding, 1.0, 200_00, LocalDate(2026, 3, 1).toStoredMillis())
        val vm = newViewModel()
        vm.setReportType(ReportType.CAPITAL_GAINS)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        var saved: Pair<String, String>? = null
        vm.exportCapitalGainsTxf { content, name -> saved = content to name; SaveOutcome.SAVED }
        assertEquals("capital-gains-2025.txf", saved?.second)
        assertTrue(saved!!.first.startsWith("V042\r\nAFinance App\r\nD12/12/2026\r\n^\r\n"))
        assertTrue(saved!!.first.contains("TD\r\nN713\r\nC1\r\nL1\r\nP10 VTI\r\nD01/10/2023\r\nD06/01/2025\r\n$1000.00\r\n$2000.00\r\n^"))
        assertEquals("Saved capital-gains-2025.txf", vm.uiState.value.exportMessage)

        // Tax software imports one tax year: a report spanning two isn't exported.
        vm.setPeriod(ReportPeriod.ALL_TIME)
        settle()
        saved = null
        vm.exportCapitalGainsTxf { content, name -> saved = content to name; SaveOutcome.SAVED }
        assertNull(saved)
        assertEquals(
            "TXF holds one tax year. Pick Last Year or dates within one year.",
            vm.uiState.value.exportMessage
        )
    }
}
