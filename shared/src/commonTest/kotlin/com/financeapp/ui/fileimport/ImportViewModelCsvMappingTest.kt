package com.financeapp.ui.fileimport

import com.financeapp.data.fileimport.CsvColumnRef
import com.financeapp.data.fileimport.CsvField
import com.financeapp.data.fileimport.CsvHeaders
import com.financeapp.data.fileimport.CsvLayoutSource
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.SavedCsvLayout
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.model.AccountType
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.test.storedTransactions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CSV import mapped from the file's own header row, with layouts saved per account. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModelCsvMappingTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var stack: ImportTestStack
    private lateinit var vm: ImportViewModel
    private var visa = 0L
    private var jointVisa = 0L

    private val chaseHeaders = listOf("Transaction Date", "Post Date", "Description", "Category", "Type", "Amount", "Memo")
    private val chase = chaseHeaders.joinToString(",") + "\n" +
        "01/15/2024,01/16/2024,KROGER,Groceries,Sale,-12.34,\n" +
        "01/20/2024,01/20/2024,PAYMENT,,Payment,500.00,\n"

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
    private val csv get() = assertNotNull(state.csvMapping)

    private suspend fun TestScope.open() {
        visa = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Visa", type = AccountType.CREDIT_CARD))
        jointVisa = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Joint Visa", type = AccountType.CREDIT_CARD))
        vm = ImportViewModel(
            stack.importRepository, stack.accountRepository, stack.payeeRepository, stack.categoryRepository,
            stack.tagRepository, stack.payeeMatcher, CategoryPredictionService(CategoryModelStore(trainingData = { emptyList() })),
            stack.csvLayoutRepository, fileDispatcher = dispatcher
        )
        advanceUntilIdle()
        vm.selectAccount(visa)
        vm.selectFormat(ImportFormat.CSV)
    }

    private fun TestScope.preview(content: String) {
        vm.previewFile(content)
        advanceUntilIdle()
    }

    private fun TestScope.importAll() {
        vm.confirmImport()
        advanceUntilIdle()
        if (state.payeeMappingStep == PayeeMappingStep.Reviewing) {
            vm.skipAllPayees()
            advanceUntilIdle()
        }
    }

    private suspend fun saved(accountId: Long, flip: Boolean, lastUsedAt: Long = 1) = stack.csvLayoutRepository.saveLayout(
        SavedCsvLayout(
            accountId = accountId, headerSignature = CsvHeaders.signature(chaseHeaders), headers = chaseHeaders,
            date = CsvColumnRef("Transaction Date", 0), description = CsvColumnRef("Description", 2),
            amount = CsvColumnRef("Amount", 5), dateFormat = DateFormat.MM_DD_YYYY, flipSigns = flip, lastUsedAt = lastUsedAt
        )
    )

    @Test
    fun `a new Chase file is mapped from its headers and previews purchases negative`() = runTest(dispatcher) {
        open()
        preview(chase)

        assertEquals(CsvLayoutSource.New, csv.source)
        assertTrue(csv.confirmed)
        assertEquals(listOf(-1234L, 50_000L), state.previewTransactions.map { it.amount })
        assertNull(state.error)
    }

    @Test
    fun `a successful import saves the layout for that account and headers`() = runTest(dispatcher) {
        open()
        preview(chase)
        vm.setCsvFlipSigns(true)
        advanceUntilIdle()
        importAll()

        assertEquals(listOf(1234L, -50_000L), stack.database.storedTransactions().map { it.amount })
        val layout = stack.csvLayoutRepository.getLayouts().single()
        assertEquals(visa, layout.accountId)
        assertEquals(CsvHeaders.signature(chaseHeaders), layout.headerSignature)
        assertEquals(CsvColumnRef("Amount", 5), layout.amount)
        assertTrue(layout.flipSigns)
        assertTrue(layout.lastUsedAt > 0)
        assertNull(state.csvMapping)
    }

    @Test
    fun `lookup a, the layout saved for this account is applied and only needs the preview checked`() = runTest(dispatcher) {
        open()
        saved(visa, flip = true)
        preview(chase)

        assertEquals(CsvLayoutSource.SavedForAccount, csv.source)
        assertTrue(csv.confirmed)
        assertEquals(listOf(1234L, -50_000L), state.previewTransactions.map { it.amount })
        importAll()
        assertEquals(2, stack.database.storedTransactions().size)
    }

    @Test
    fun `lookup b, a layout saved for another account is offered and must be confirmed`() = runTest(dispatcher) {
        open()
        saved(jointVisa, flip = true)
        preview(chase)

        assertEquals(CsvLayoutSource.SavedForOtherAccount("Joint Visa"), csv.source)
        assertFalse(csv.confirmed)
        assertEquals("Using the layout saved for Joint Visa. Check the signs below, then confirm.", csv.message)
        assertEquals(listOf(1234L, -50_000L), state.previewTransactions.map { it.amount })

        vm.confirmImport()
        advanceUntilIdle()
        assertEquals("Check the preview, then confirm the column layout before importing.", state.error)
        assertEquals(emptyList(), stack.database.storedTransactions())

        vm.setCsvFlipSigns(false) // the user sees the signs are wrong for this card
        advanceUntilIdle()
        vm.confirmCsvLayout()
        importAll()
        assertEquals(listOf(-1234L, 50_000L), stack.database.storedTransactions().map { it.amount })
        // Saved for this account too; the other account's layout is untouched.
        val layouts = stack.csvLayoutRepository.getLayouts().associateBy { it.accountId }
        assertFalse(layouts.getValue(visa).flipSigns)
        assertTrue(layouts.getValue(jointVisa).flipSigns)
    }

    @Test
    fun `lookup c, changed headers are pre-filled by name from the account's last layout`() = runTest(dispatcher) {
        open()
        saved(visa, flip = true)
        // The bank dropped Post Date and renamed nothing else: positions all moved.
        preview("Transaction Date,Description,Category,Type,Amount,Memo\n01/15/2024,KROGER,Groceries,Sale,12.34,\n")

        assertEquals(CsvLayoutSource.New, csv.source)
        assertEquals(listOf(0, 1, 4), listOf(csv.mapping.date, csv.mapping.description, csv.mapping.amount))
        assertTrue(csv.mapping.flipSigns)
        assertEquals(listOf(-1234L), state.previewTransactions.map { it.amount })
    }

    @Test
    fun `choosing another account looks the layout up again`() = runTest(dispatcher) {
        open()
        saved(jointVisa, flip = true)
        preview(chase)
        assertEquals(CsvLayoutSource.SavedForOtherAccount("Joint Visa"), csv.source)

        vm.selectAccount(jointVisa)
        advanceUntilIdle()
        assertEquals(CsvLayoutSource.SavedForAccount, csv.source)
        assertTrue(csv.confirmed)
    }

    @Test
    fun `debit and credit columns can be chosen instead of one amount`() = runTest(dispatcher) {
        open()
        preview("Status,Posted,Payee,Out,In\nCleared,01/15/2024,STORE,12.00,\nCleared,01/16/2024,PAYMENT,,500.00\n")
        assertEquals(listOf(CsvField.DATE, CsvField.AMOUNT), csv.mapping.missingFields)
        assertEquals(emptyList(), state.previewTransactions)

        vm.setCsvColumn(CsvField.DATE, 1)
        vm.setCsvSplitDebitCredit(true)
        vm.setCsvColumn(CsvField.DEBIT, 3)
        vm.setCsvColumn(CsvField.CREDIT, 4)
        advanceUntilIdle()

        assertEquals(listOf(-1200L, 50_000L), state.previewTransactions.map { it.amount })
        importAll()
        val layout = stack.csvLayoutRepository.getLayouts().single()
        assertTrue(layout.splitDebitCredit)
        assertEquals(CsvColumnRef("Out", 3), layout.debit)
        assertEquals(CsvColumnRef("In", 4), layout.credit)
        assertNull(layout.amount)
    }

    @Test
    fun `importing is refused until the required columns are chosen`() = runTest(dispatcher) {
        open()
        preview("When,What,How Much\n01/15/2024,A,-1.00\n")
        vm.confirmImport()
        advanceUntilIdle()
        assertEquals("Choose the column for: Date, Description, Amount.", state.error)
    }

    @Test
    fun `a file with no header row must be mapped by column number and is not saved`() = runTest(dispatcher) {
        open()
        preview("25.00,Gym,31/01/2024\n-4.00,Coffee,01/02/2024\n")
        assertEquals(CsvLayoutSource.NoHeader, csv.source)
        assertEquals("Column 1 — e.g. 25.00", csv.file.columns[0].label)
        assertEquals(emptyList(), state.previewTransactions)

        vm.setCsvColumn(CsvField.AMOUNT, 0)
        vm.setCsvColumn(CsvField.DESCRIPTION, 1)
        vm.setCsvColumn(CsvField.DATE, 2) // the format is detected from the column's values
        advanceUntilIdle()
        assertEquals(DateFormat.DD_MM_YYYY, csv.mapping.dateFormat)
        assertEquals(listOf(2500L, -400L), state.previewTransactions.map { it.amount })

        importAll()
        assertEquals(2, stack.database.storedTransactions().size)
        assertEquals(emptyList(), stack.csvLayoutRepository.getLayouts())
    }

    @Test
    fun `the date format can be overridden`() = runTest(dispatcher) {
        open()
        preview("Date,Description,Amount\n01/02/2024,A,-1.00\n")
        assertEquals("2024-01-02", state.previewTransactions.single().date.toString())
        vm.setCsvDateFormat(DateFormat.DD_MM_YYYY)
        advanceUntilIdle()
        assertEquals("2024-02-01", state.previewTransactions.single().date.toString())
    }

    @Test
    fun `cancelling forgets the mapping`() = runTest(dispatcher) {
        open()
        preview(chase)
        vm.cancelPreview()
        assertNull(state.csvMapping)
        assertEquals(emptyList(), state.previewTransactions)
    }

    @Test
    fun `an empty CSV file shows an error`() = runTest(dispatcher) {
        open()
        preview("")
        assertEquals("This CSV file is empty.", state.error)
        assertNull(state.csvMapping)
        assertFalse(state.isImporting)
    }
}
