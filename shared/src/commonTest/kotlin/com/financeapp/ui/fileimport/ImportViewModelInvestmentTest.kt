package com.financeapp.ui.fileimport

import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.test.ImportTestStack
import com.financeapp.test.InvestmentOfxSamples.AAPL
import com.financeapp.test.InvestmentOfxSamples.buy
import com.financeapp.test.InvestmentOfxSamples.cash
import com.financeapp.test.InvestmentOfxSamples.sell
import com.financeapp.test.InvestmentOfxSamples.statement
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.test.storedTransactions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Importing a brokerage statement (OFX INVSTMTRS) through the import screen's view model (TODO 3.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModelInvestmentTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var stack: ImportTestStack
    private lateinit var vm: ImportViewModel
    private var accountId = 0L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        stack = ImportTestStack(createTestDatabase(), dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetTestMain()
    }

    private val state get() = vm.uiState.value

    private suspend fun TestScope.open() {
        accountId = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        vm = ImportViewModel(
            stack.importRepository, stack.accountRepository, stack.payeeRepository, stack.categoryRepository,
            stack.tagRepository, stack.payeeMatcher, CategoryPredictionService(CategoryModelStore(trainingData = { emptyList() })),
            stack.csvLayoutRepository
        )
        advanceUntilIdle()
        vm.selectAccount(accountId)
        vm.selectFormat(ImportFormat.OFX_QFX)
    }

    private val file = statement(
        cash("C1", "20240102", "5000.00", "Deposit") +
            buy("B1", "20240105", AAPL, "10", "150.00", "-1501.00") +
            sell("S1", "20240210", AAPL, "-4", "250.00", "999.00")
    )

    @Test
    fun `a brokerage statement previews its trades, not register rows`() = runTest(dispatcher) {
        open()

        vm.previewFile(file)
        advanceUntilIdle()

        assertEquals(emptyList(), state.previewTransactions)
        assertEquals(listOf(InvestmentAction.CASH, InvestmentAction.BUY, InvestmentAction.SELL), state.previewInvestmentTransactions.map { it.action })
        assertEquals("X12345678", state.previewAccountNumber)
    }

    @Test
    fun `importing applies the trades straight away, with no payee review`() = runTest(dispatcher) {
        open()
        vm.previewFile(file)
        advanceUntilIdle()

        vm.confirmImport()
        advanceUntilIdle()

        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        val summary = state.lastImportSummary!!
        assertEquals(3, summary.imported)
        assertEquals(0, summary.duplicates)
        assertEquals(emptyList(), state.previewInvestmentTransactions)
        assertNull(state.error)
        val holding = stack.investmentRepository.getHoldingsByAccount(accountId).first().single()
        assertEquals("AAPL", holding.symbol)
        assertEquals(6.0, holding.shares, 1e-9)
        assertEquals(listOf(5000_00L, -1501_00L, 999_00L), stack.database.storedTransactions().map { it.amount })
        assertTrue(stack.database.storedTransactions().all { it.payeeName == null })
    }

    @Test
    fun `a second import of the same statement reports duplicates and rows it couldn't apply`() = runTest(dispatcher) {
        open()
        vm.previewFile(file)
        advanceUntilIdle()
        vm.confirmImport()
        advanceUntilIdle()

        vm.previewFile(file + "") // the same statement again
        advanceUntilIdle()
        vm.confirmImport()
        advanceUntilIdle()
        assertEquals(3, state.lastImportSummary!!.duplicates)

        vm.previewFile(statement(sell("S9", "20240301", AAPL, "-100", "250.00", "25000.00")))
        advanceUntilIdle()
        vm.confirmImport()
        advanceUntilIdle()

        val summary = state.lastImportSummary!!
        assertEquals(0, summary.imported)
        assertEquals(1, summary.errors)
        assertTrue(summary.notApplied.single().contains("only 6 were held"), summary.notApplied.single())
    }

    @Test
    fun `cancelling the preview clears the trades`() = runTest(dispatcher) {
        open()
        vm.previewFile(file)
        advanceUntilIdle()

        vm.cancelPreview()

        assertEquals(emptyList(), state.previewInvestmentTransactions)
    }

    @Test
    fun `a Quicken QIF brokerage export imports its trades like a brokerage OFX`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.QIF)
        val qif = "!Type:Security\nNApple Inc\nSAAPL\n^\n!Type:Invst\n" +
            "D01/02'24\nNXIn\nT2,000.00\nL[Checking]\n^\n" +
            "D01/05'24\nNBuy\nYApple Inc\nQ10\nT1,501.00\n^\n" +
            "D03/01'24\nNStkSplit\nYApple Inc\nQ20\n^\n"

        vm.previewFile(qif)
        advanceUntilIdle()
        assertEquals(listOf(InvestmentAction.CASH, InvestmentAction.BUY, InvestmentAction.SPLIT), state.previewInvestmentTransactions.map { it.action })

        vm.confirmImport()
        advanceUntilIdle()

        assertNull(state.error)
        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertEquals(3, state.lastImportSummary!!.imported)
        val holding = stack.investmentRepository.getHoldingsByAccount(accountId).first().single()
        assertEquals("AAPL", holding.symbol)
        assertEquals(20.0, holding.shares, 1e-9)
        assertEquals(1501_00L, holding.costBasis)
    }

    @Test
    fun `an account with bank and brokerage rows imports both, reviewing the bank rows' payees`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.QIF)
        val qif = "!Account\nNBroker\nTInvst\n^\n!Type:Bank\nD01/02/2024\nT500.00\nPEmployer\n^\nD13/45/2024\nT1.00\nPBad\n^\n" +
            "!Type:Invst\nD01/05/2024\nNBuy\nYAAPL\nQ1\nT150.00\n^\n"
        vm.previewFile(qif)
        advanceUntilIdle()

        vm.confirmImport()
        advanceUntilIdle()
        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)
        vm.skipAllPayees()
        advanceUntilIdle()

        assertNull(state.error)
        assertEquals(listOf(500_00L, -150_00L), stack.database.storedTransactions().map { it.amount })
        val summary = state.lastImportSummary!!
        assertEquals(listOf(3, 2, 1), listOf(summary.totalInFile, summary.imported, summary.errors))
        assertEquals(emptyList(), state.previewInvestmentTransactions)
        assertEquals(emptyList(), state.previewTransactions)
    }
}
