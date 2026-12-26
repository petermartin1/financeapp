package com.financeapp.ui.fileimport

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.fileimport.CsvField
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.ImportSummary
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MatchType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeAlias
import com.financeapp.domain.model.Tag
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.aliasNames
import com.financeapp.test.createTestDatabase
import com.financeapp.test.payeeNames
import com.financeapp.test.storedTransactions
import com.financeapp.test.tagIdsOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * ImportViewModel driven end to end over real repositories and H2. Every coroutine (view model and
 * repositories) runs on one test dispatcher, so advanceUntilIdle() completes each step.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModelTest {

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

    /** Creates the account and the view model, then lets the initial loads finish. */
    private suspend fun TestScope.open(selectAccount: Boolean = true) {
        accountId = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        vm = ImportViewModel(
            importRepository = stack.importRepository,
            accountRepository = stack.accountRepository,
            payeeRepository = stack.payeeRepository,
            categoryRepository = stack.categoryRepository,
            tagRepository = stack.tagRepository,
            payeeMatcher = stack.payeeMatcher,
            categoryPredictionService = CategoryPredictionService(CategoryModelStore(trainingData = { emptyList() })),
            csvLayoutRepository = stack.csvLayoutRepository,
            fileDispatcher = dispatcher
        )
        advanceUntilIdle()
        if (selectAccount) vm.selectAccount(accountId)
    }

    private suspend fun remember(rawName: String, payeeId: Long, categoryId: Long? = null) {
        stack.payeeMatchingRepository.batchInsertAliases(listOf(PayeeAlias(
            aliasName = rawName, canonicalPayeeId = payeeId, matchType = MatchType.MANUAL, confidence = null,
            preferredCategoryId = categoryId, createdAt = Instant.fromEpochMilliseconds(0)
        )))
    }

    private suspend fun category(name: String) =
        stack.categoryRepository.insertCategory(Category(name = name, type = CategoryType.EXPENSE))

    private fun qif(vararg rows: Pair<String, String>) =
        "!Type:Bank\n" + rows.joinToString("") { (payee, amount) -> "D01/15/2024\nT$amount\nP$payee\n^\n" }

    private fun TestScope.preview(content: String, format: ImportFormat = ImportFormat.QIF) {
        vm.selectFormat(format)
        vm.previewFile(content)
        advanceUntilIdle()
    }

    // --- loading and preview ---

    @Test
    fun `opening the screen loads accounts, payees, categories and tags`() = runTest(dispatcher) {
        stack.payeeRepository.insertPayee(Payee(name = "Kroger"))
        val groceries = category("Groceries")
        stack.tagRepository.insertTag(Tag(name = "Vacation", color = null))

        open()

        assertEquals(listOf("Checking"), state.accounts.map { it.name })
        assertEquals(listOf("Kroger"), state.allPayees.map { it.name })
        assertTrue(state.allCategories.any { it.id == groceries })
        assertEquals(listOf("Vacation"), state.allTags.map { it.name })
    }

    @Test
    fun `previewing an OFX file lists its rows and how many could not be read`() = runTest(dispatcher) {
        open()
        preview(
            "<OFX><BANKACCTFROM><ACCTID>1</BANKACCTFROM><BANKTRANLIST>" +
                "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240115<TRNAMT>-42.10<FITID>F1<NAME>SHOP</STMTTRN>" +
                "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240116<TRNAMT>??<FITID>F2<NAME>BAD</STMTTRN>" +
                "</BANKTRANLIST></OFX>",
            ImportFormat.OFX_QFX
        )

        assertEquals(listOf(-4210L), state.previewTransactions.map { it.amount })
        assertEquals(1, state.previewSkippedRows)
        assertFalse(state.isImporting)
        assertNull(state.error)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `an unreadable file shows the parser's error and no preview`() = runTest(dispatcher) {
        open()
        preview("not an ofx file", ImportFormat.OFX_QFX)

        assertEquals("Couldn't read this OFX/QFX file. No <OFX> tag found", state.error)
        assertEquals(emptyList(), state.previewTransactions)
        assertFalse(state.isImporting)
    }

    @Test
    fun `the QIF format reads QIF records`() = runTest(dispatcher) {
        open()
        preview(qif("Coffee" to "-4.50"))
        assertEquals(listOf("Coffee" to -450L), state.previewTransactions.map { it.name to it.amount })
    }

    @Test
    fun `a Chase CSV is mapped from its headers and keeps its signs`() = runTest(dispatcher) {
        open()
        preview(
            "Transaction Date,Post Date,Description,Category,Type,Amount,Memo\n01/15/2024,01/16/2024,UBER,Travel,Sale,-23.10,\n",
            ImportFormat.CSV
        )
        assertEquals(listOf("UBER" to -2310L), state.previewTransactions.map { it.name to it.amount })
        assertEquals(LocalDate(2024, 1, 15), state.previewTransactions.single().date)
    }

    @Test
    fun `a Citi CSV is mapped to separate debit and credit columns`() = runTest(dispatcher) {
        open()
        preview(
            "Status,Date,Description,Debit,Credit\nCleared,01/15/2024,STORE,12.00,\nCleared,01/16/2024,PAYMENT,,500.00\n",
            ImportFormat.CSV
        )
        assertEquals(listOf(-1200L, 50_000L), state.previewTransactions.map { it.amount })
    }

    @Test
    fun `a generic CSV is mapped from its Date, Amount and Description headers`() = runTest(dispatcher) {
        open()
        preview("Date,Amount,Description\n01/15/2024,-9.99,Spotify\n", ImportFormat.CSV)
        assertEquals(listOf("Spotify" to -999L), state.previewTransactions.map { it.name to it.amount })
    }

    @Test
    fun `a CSV's chosen columns drive the preview and refresh re-reads the same file`() = runTest(dispatcher) {
        open()
        preview("25.00,Gym,2024-01-31\n", ImportFormat.CSV)
        vm.setCsvColumn(CsvField.DATE, 2)
        vm.setCsvColumn(CsvField.AMOUNT, 0)
        vm.setCsvColumn(CsvField.DESCRIPTION, 1)
        advanceUntilIdle()
        assertEquals(DateFormat.YYYY_MM_DD, state.csvMapping?.mapping?.dateFormat)
        assertEquals(listOf(2500L), state.previewTransactions.map { it.amount })

        vm.setCsvFlipSigns(true)
        vm.refreshPreview()
        advanceUntilIdle()

        assertEquals(listOf(-2500L), state.previewTransactions.map { it.amount })
    }

    @Test
    fun `refresh does nothing before a file has been chosen`() = runTest(dispatcher) {
        open()
        vm.refreshPreview()
        advanceUntilIdle()
        assertFalse(state.isImporting)
        assertEquals(emptyList(), state.previewTransactions)
    }

    @Test
    fun `cancelling the preview forgets the file`() = runTest(dispatcher) {
        open()
        preview(qif("Coffee" to "-4.50"))

        vm.cancelPreview()
        vm.refreshPreview()
        advanceUntilIdle()

        assertEquals(emptyList(), state.previewTransactions)
        assertNull(state.fileContent)
    }

    // --- import without review ---

    @Test
    fun `confirming with nothing previewed does nothing`() = runTest(dispatcher) {
        open()
        vm.confirmImport()
        advanceUntilIdle()
        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertNull(state.lastImportSummary)
    }

    @Test
    fun `when every name is remembered the file imports straight away with remembered payees and categories`() = runTest(dispatcher) {
        val groceries = category("Groceries")
        val kroger = stack.payeeRepository.insertPayee(Payee(name = "Kroger"))
        remember("KROGER #555", kroger, groceries)
        open()
        preview(qif("KROGER #555" to "-87.65", "KROGER #555" to "-12.35"))

        vm.confirmImport()
        advanceUntilIdle()

        val rows = stack.database.storedTransactions()
        assertEquals(listOf(-8765L, -1235L), rows.map { it.amount })
        assertTrue(rows.all { it.payeeName == "Kroger" && it.categoryId == groceries && it.accountId == accountId })
        assertEquals(ImportSummary(totalInFile = 2, imported = 2, duplicates = 0, errors = 0), state.lastImportSummary)
        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertEquals(emptyList(), state.previewTransactions)
        assertNull(state.fileContent)
    }

    @Test
    fun `a remembered payee without a preferred category falls back to the payee's default category`() = runTest(dispatcher) {
        val fuel = category("Gas & Fuel")
        val shell = stack.payeeRepository.insertPayee(Payee(name = "Shell", defaultCategoryId = fuel))
        remember("SHELL OIL 123", shell)
        open()
        preview(qif("SHELL OIL 123" to "-40.00"))

        vm.confirmImport()
        advanceUntilIdle()

        assertEquals(fuel, stack.database.storedTransactions().single().categoryId)
    }

    @Test
    fun `rows the preview could not read are added to the summary as errors`() = runTest(dispatcher) {
        val kroger = stack.payeeRepository.insertPayee(Payee(name = "Kroger"))
        remember("KROGER", kroger)
        open()
        preview(qif("KROGER" to "-1.00") + "D13/45/2024\nT-2.00\nPBAD\n^\n")
        assertEquals(1, state.previewSkippedRows)

        vm.confirmImport()
        advanceUntilIdle()

        assertEquals(ImportSummary(totalInFile = 2, imported = 1, duplicates = 0, errors = 1), state.lastImportSummary)
    }

    @Test
    fun `checks never go to payee review`() = runTest(dispatcher) {
        open()
        preview("!Type:Bank\nD01/15/2024\nT-500.00\nN1001\nPCHECK 1001\n^\n")

        vm.confirmImport()
        advanceUntilIdle()

        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        val row = stack.database.storedTransactions().single()
        assertNull(row.payeeName)
        assertEquals("1001", row.checkNumber)
    }

    @Test
    fun `an import that the database rejects shows the error and leaves the review`() = runTest(dispatcher) {
        val kroger = stack.payeeRepository.insertPayee(Payee(name = "Kroger"))
        remember("KROGER", kroger)
        open()
        vm.selectAccount(9_999) // no such account: the insert violates the foreign key
        preview(qif("KROGER" to "-1.00"))

        vm.confirmImport()
        advanceUntilIdle()

        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertTrue(state.error != null)
        assertNull(state.lastImportSummary)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    // --- payee review ---

    private suspend fun TestScope.reviewOf(vararg rows: Pair<String, String>) {
        open()
        preview(qif(*rows))
        vm.confirmImport()
        advanceUntilIdle()
    }

    @Test
    fun `unknown names open the review, sorted by name`() = runTest(dispatcher) {
        reviewOf("zappos" to "-1.00", "Amazon" to "-2.00", "best buy" to "-3.00")

        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)
        assertEquals(listOf("Amazon", "best buy", "zappos"), state.unresolvedPayees.map { it.importedName })
        assertEquals(0, state.currentPayeeIndex)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `a keyword the app recognises is suggested for review, never the plain deposit or withdrawal default`() = runTest(dispatcher) {
        val coffee = category("Coffee Shops")
        category("Miscellaneous")
        reviewOf("STARBUCKS 0042" to "-5.25", "ZQX TRADING" to "-9.00")

        val suggestion = state.categorySuggestions["STARBUCKS 0042"]
        assertEquals(coffee, suggestion?.categoryId)
        assertEquals(false, suggestion?.autoApply)
        assertTrue(suggestion!!.reason.contains("Coffee Shops"))
        assertFalse("ZQX TRADING" in state.categorySuggestions)
    }

    @Test
    fun `creating a new payee with category, tags and remember stores all of them`() = runTest(dispatcher) {
        val coffee = category("Coffee Shops")
        val treat = stack.tagRepository.insertTag(Tag(name = "Treat", color = null))
        reviewOf("SQ *BLUE BOTTLE" to "-6.50")

        vm.createNewPayee("Blue Bottle", coffee, listOf(treat), remember = true)
        vm.nextPayee() // last payee -> import
        advanceUntilIdle()

        val row = stack.database.storedTransactions().single()
        assertEquals("Blue Bottle", row.payeeName)
        assertEquals(coffee, row.categoryId)
        assertEquals(listOf(treat), stack.database.tagIdsOf(row.id))
        assertEquals(listOf("sq blue bottle"), stack.database.aliasNames())
        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
    }

    @Test
    fun `mapping to an existing payee without choosing a category uses the payee's default`() = runTest(dispatcher) {
        val groceries = category("Groceries")
        val kroger = stack.payeeRepository.insertPayee(Payee(name = "Kroger", defaultCategoryId = groceries))
        reviewOf("KRGR FUEL CTR" to "-30.00")

        vm.mapToExistingPayee(kroger, categoryId = null, tagIds = emptyList(), remember = false)
        vm.nextPayee()
        advanceUntilIdle()

        val row = stack.database.storedTransactions().single()
        assertEquals("Kroger", row.payeeName)
        assertEquals(groceries, row.categoryId)
        assertEquals(emptyList(), stack.database.aliasNames())
    }

    @Test
    fun `a payee created earlier in the review can be reused for a later name`() = runTest(dispatcher) {
        val shopping = category("Shopping")
        reviewOf("AMAZON MKTPLACE" to "-10.00", "AMZN DIGITAL" to "-2.99")
        // Sorted: "AMAZON MKTPLACE" first.
        vm.createNewPayee("Amazon", shopping, emptyList(), remember = false)
        vm.nextPayee()
        val tempId = state.recentlyCreatedPayees.single().id
        assertTrue(tempId < 0, "in-review payees use negative temporary ids")

        vm.mapToExistingPayee(tempId, categoryId = null, tagIds = emptyList(), remember = false)
        vm.nextPayee()
        advanceUntilIdle()

        assertEquals(listOf("Amazon"), stack.database.payeeNames())
        val rows = stack.database.storedTransactions()
        assertEquals(listOf("Amazon", "Amazon"), rows.map { it.payeeName })
        assertEquals(listOf(shopping, shopping), rows.map { it.categoryId })
    }

    @Test
    fun `moving to the next name suggests a similar payee created earlier in this review`() = runTest(dispatcher) {
        reviewOf("WALMART SUPERCENTER 1" to "-1.00", "WALMART SUPERCENTER 2" to "-2.00")

        vm.createNewPayee("Walmart Supercenter", null, emptyList(), remember = false)
        vm.nextPayee()

        assertEquals(1, state.currentPayeeIndex)
        assertEquals(listOf("Walmart Supercenter"), state.similarRecentlyCreated.map { it.name })
    }

    @Test
    fun `previous goes back one name and stops at the first`() = runTest(dispatcher) {
        reviewOf("A SHOP" to "-1.00", "B SHOP" to "-2.00")
        vm.previousPayee()
        assertEquals(0, state.currentPayeeIndex)

        vm.nextPayee()
        vm.previousPayee()

        assertEquals(0, state.currentPayeeIndex)
        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)
    }

    @Test
    fun `skipping a name imports it under its own name as a new payee`() = runTest(dispatcher) {
        reviewOf("CORNER DELI" to "-8.00")

        vm.skipPayee()
        advanceUntilIdle()

        assertEquals("CORNER DELI", stack.database.storedTransactions().single().payeeName)
        assertEquals(emptyList(), stack.database.aliasNames())
    }

    @Test
    fun `skip all keeps decisions already made and imports the rest under their own names`() = runTest(dispatcher) {
        reviewOf("ALPHA" to "-1.00", "BETA" to "-2.00", "GAMMA" to "-3.00")
        vm.createNewPayee("Alpha Inc", null, emptyList(), remember = false)
        vm.nextPayee()

        vm.skipAllPayees()
        advanceUntilIdle()

        assertEquals(listOf("Alpha Inc", "BETA", "GAMMA"), stack.database.storedTransactions().map { it.payeeName })
    }

    @Test
    fun `cancelling the review keeps the preview and forgets the decisions`() = runTest(dispatcher) {
        reviewOf("ALPHA" to "-1.00", "BETA" to "-2.00")
        vm.createNewPayee("Alpha Inc", null, emptyList(), remember = false)
        vm.nextPayee()

        vm.cancelMapping()

        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertEquals(emptyMap(), state.payeeMappings)
        assertEquals(emptyList(), state.recentlyCreatedPayees)
        assertEquals(0, state.currentPayeeIndex)
        assertEquals(2, state.previewTransactions.size)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `decisions on a name with no current payee are ignored`() = runTest(dispatcher) {
        open()
        vm.createNewPayee("Ghost", null, emptyList(), remember = true)
        vm.mapToExistingPayee(1, null, emptyList(), remember = true)
        vm.skipPayee()
        assertEquals(emptyMap(), state.payeeMappings)
    }

    @Test
    fun `cancelling while names are being analysed stops the import`() = runTest(dispatcher) {
        val kroger = stack.payeeRepository.insertPayee(Payee(name = "Kroger"))
        remember("KROGER", kroger)
        open()
        preview(qif("KROGER" to "-1.00"))

        vm.confirmImport()
        assertEquals(PayeeMappingStep.Analyzing, state.payeeMappingStep)
        vm.cancelMapping()
        advanceUntilIdle()

        assertEquals(emptyList(), stack.database.storedTransactions())
        assertNull(state.lastImportSummary)
    }

    // --- legacy direct import and result handling ---

    @Test
    fun `the direct import path imports the file into the selected account`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.QIF)
        vm.importFile(qif("Coffee" to "-4.50", "Paycheck" to "1500.00"))
        advanceUntilIdle()

        assertEquals(listOf(-450L, 150_000L), stack.database.storedTransactions().map { it.amount })
        assertEquals(2, state.lastImportSummary?.imported)
        assertFalse(state.isImporting)
    }

    @Test
    fun `the direct import path does nothing without an account`() = runTest(dispatcher) {
        open()
        // A second screen instance on which no account has been chosen.
        val noAccountVm = ImportViewModel(
            stack.importRepository, stack.accountRepository, stack.payeeRepository, stack.categoryRepository,
            stack.tagRepository, stack.payeeMatcher, CategoryPredictionService(CategoryModelStore({ emptyList() })),
            stack.csvLayoutRepository
        )
        noAccountVm.importFile(qif("Coffee" to "-4.50"))
        advanceUntilIdle()

        assertEquals(emptyList(), stack.database.storedTransactions())
        assertFalse(noAccountVm.uiState.value.isImporting)
    }

    @Test
    fun `a direct import of an unreadable file shows the error`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.CSV)
        vm.importFile("")
        advanceUntilIdle()

        assertEquals("Empty CSV file", state.error)
        assertFalse(state.isImporting)
    }

    @Test
    fun `clearing the result removes the summary and the error`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.QIF)
        vm.importFile(qif("Coffee" to "-4.50"))
        advanceUntilIdle()

        vm.clearResult()

        assertNull(state.lastImportSummary)
        assertNull(state.error)
    }

    // --- multi-account files (TODO 0.15) ---

    private fun ofxStatement(acctId: String, type: String, vararg rows: Pair<String, String>, currency: String = "USD") =
        "<STMTTRNRS><STMTRS><CURDEF>$currency<BANKACCTFROM><BANKID>1<ACCTID>$acctId<ACCTTYPE>$type</BANKACCTFROM><BANKTRANLIST>" +
            rows.joinToString("") { (fitId, amount) ->
                "<STMTTRN><TRNTYPE>OTHER<DTPOSTED>20240115<TRNAMT>$amount<FITID>$fitId<NAME>ROW $fitId</STMTTRN>"
            } +
            "</BANKTRANLIST></STMTRS></STMTTRNRS>"

    private val twoAccountOfx = "<OFX><BANKMSGSRSV1>" +
        ofxStatement("CHK-1234", "CHECKING", "C1" to "-10.00") +
        ofxStatement("SAV-9876", "SAVINGS", "S1" to "500.00", "S2" to "??") +
        "</BANKMSGSRSV1></OFX>"

    @Test
    fun `a multi-account OFX file asks which account to import and previews nothing until one is picked`() = runTest(dispatcher) {
        open()
        preview(twoAccountOfx, ImportFormat.OFX_QFX)

        assertEquals(2, state.previewSections.size)
        assertTrue(state.previewSections[0].label.contains("1234"), state.previewSections[0].label)
        assertTrue(state.previewSections[1].label.contains("9876"), state.previewSections[1].label)
        assertEquals(emptyList(), state.previewTransactions)
        assertNull(state.error)

        vm.selectSection(1)
        assertEquals(listOf("S1"), state.previewTransactions.map { it.fitId })
        assertEquals(1, state.previewSkippedRows)

        vm.selectSection(0)
        assertEquals(listOf("C1"), state.previewTransactions.map { it.fitId })
        assertEquals(0, state.previewSkippedRows)
    }

    @Test
    fun `importing a picked account section imports only that account's rows`() = runTest(dispatcher) {
        open()
        preview(twoAccountOfx, ImportFormat.OFX_QFX)
        vm.selectSection(1)
        vm.confirmImport()
        advanceUntilIdle()
        vm.skipAllPayees()
        advanceUntilIdle()

        assertEquals(listOf(50_000L), stack.database.storedTransactions().map { it.amount })
        assertEquals(1, state.lastImportSummary?.errors)
    }

    @Test
    fun `a multi-account QIF file asks which account to import`() = runTest(dispatcher) {
        open()
        preview(
            "!Account\nNChecking\nTBank\n^\n!Type:Bank\nD01/15/2024\nT-4.50\nPCoffee\n^\n" +
                "!Account\nNSavings\nTBank\n^\n!Type:Bank\nD01/16/2024\nT100.00\nPInterest\n^\n"
        )

        assertEquals(listOf("Checking", "Savings"), state.previewSections.map { it.label })
        vm.selectSection(1)
        assertEquals(listOf("Interest"), state.previewTransactions.map { it.name })
    }

    @Test
    fun `a statement for a different account number than the target account warns`() = runTest(dispatcher) {
        open() // the test account's number is ****1234
        preview("<OFX>" + ofxStatement("000099998888", "CHECKING", "X1" to "-1.00") + "</OFX>", ImportFormat.OFX_QFX)

        val warning = state.accountMismatchWarning
        assertTrue(warning != null && warning.contains("8888") && warning.contains("1234"), warning)
    }

    @Test
    fun `a statement whose number ends like the target account's does not warn`() = runTest(dispatcher) {
        open() // ****1234
        preview("<OFX>" + ofxStatement("5555001234", "CHECKING", "X1" to "-1.00") + "</OFX>", ImportFormat.OFX_QFX)
        assertNull(state.accountMismatchWarning)

        // Picking a section of a multi-account file re-checks against that section's number.
        preview(twoAccountOfx, ImportFormat.OFX_QFX)
        vm.selectSection(0)
        assertNull(state.accountMismatchWarning)
        vm.selectSection(1)
        assertTrue(state.accountMismatchWarning?.contains("9876") == true)
    }

    @Test
    fun `a statement in another currency than the target account is refused, not imported as dollars`() = runTest(dispatcher) {
        open() // the test account is USD
        preview("<OFX>" + ofxStatement("5555001234", "CHECKING", "X1" to "-1.00", currency = "EUR") + "</OFX>", ImportFormat.OFX_QFX)

        val error = state.currencyMismatchError
        assertTrue(error != null && error.contains("EUR") && error.contains("USD"), error)

        vm.confirmImport()
        advanceUntilIdle()
        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertEquals(error, state.error)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `a statement in the account's own currency, or with no currency, is not flagged`() = runTest(dispatcher) {
        open()
        preview("<OFX>" + ofxStatement("5555001234", "CHECKING", "X1" to "-1.00", currency = "usd") + "</OFX>", ImportFormat.OFX_QFX)
        assertNull(state.currencyMismatchError)

        // QIF and CSV files carry no currency, so they are never flagged.
        preview("!Type:Bank\nD01/15/2024\nT-4.50\nPCoffee\n^\n")
        assertNull(state.currencyMismatchError)
    }

    @Test
    fun `picking a foreign-currency section of a multi-account file flags only that section`() = runTest(dispatcher) {
        open()
        preview(
            "<OFX><BANKMSGSRSV1>" +
                ofxStatement("CHK-1234", "CHECKING", "C1" to "-10.00") +
                ofxStatement("EUR-5678", "SAVINGS", "E1" to "5.00", currency = "EUR") +
                "</BANKMSGSRSV1></OFX>",
            ImportFormat.OFX_QFX
        )
        vm.selectSection(0)
        assertNull(state.currencyMismatchError)
        vm.selectSection(1)
        assertTrue(state.currencyMismatchError?.contains("EUR") == true)
    }

    // --- files dropped onto the window (TODO 5.3) ---

    private val dropDir by lazy { java.nio.file.Files.createTempDirectory("dropped").toFile() }

    private fun dropped(name: String, content: String = "") =
        java.io.File(dropDir, name).apply { writeText(content) }

    @Test
    fun `a dropped file is previewed in the format its extension names`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.OFX_QFX)

        vm.previewDroppedFiles(listOf(dropped("export.qif", qif("Kroger" to "-12.34", "Shell" to "-40.00"))))
        advanceUntilIdle()

        assertEquals(ImportFormat.QIF, state.selectedFormat)
        assertEquals(listOf("Kroger", "Shell"), state.previewTransactions.map { it.name })
        assertEquals(listOf(-1234L, -4000L), state.previewTransactions.map { it.amount })
        assertNull(state.error)
        assertFalse(state.isImporting)
    }

    @Test
    fun `a dropped csv is mapped from its header row`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.QIF)

        vm.previewDroppedFiles(listOf(dropped("activity.csv", "Date,Amount,Description\n01/15/2024,-5.00,Coffee\n")))
        advanceUntilIdle()

        assertEquals(ImportFormat.CSV, state.selectedFormat)
        assertEquals(listOf("Coffee"), state.previewTransactions.map { it.name })
    }

    @Test
    fun `a dropped file waits for an account to be chosen`() = runTest(dispatcher) {
        open(selectAccount = false)

        vm.previewDroppedFiles(listOf(dropped("export.qif", qif("Kroger" to "-1.00"))))
        advanceUntilIdle()

        assertEquals("Choose the account to import into, then drop the file again.", state.error)
        assertTrue(state.previewTransactions.isEmpty())
    }

    @Test
    fun `dropping several files at once is refused`() = runTest(dispatcher) {
        open()

        vm.previewDroppedFiles(listOf(dropped("a.qif", qif("A" to "-1.00")), dropped("b.qif", qif("B" to "-1.00"))))
        advanceUntilIdle()

        assertEquals("Drop one file at a time.", state.error)
        assertTrue(state.previewTransactions.isEmpty())
    }

    @Test
    fun `a dropped file of another type is refused with the supported types`() = runTest(dispatcher) {
        open()

        vm.previewDroppedFiles(listOf(dropped("receipt.pdf", "%PDF")))
        advanceUntilIdle()

        assertEquals("Can't import receipt.pdf: drop an .ofx, .qfx, .qif or .csv file.", state.error)
        assertEquals(ImportFormat.OFX_QFX, state.selectedFormat)
    }

    @Test
    fun `a dropped file that can't be read is reported`() = runTest(dispatcher) {
        open()

        vm.previewDroppedFiles(listOf(java.io.File(dropDir, "gone.ofx")))
        advanceUntilIdle()

        assertTrue(state.error!!.startsWith("Couldn't read gone.ofx"), state.error)
        assertFalse(state.isImporting)
        assertTrue(state.previewTransactions.isEmpty())
    }

    @Test
    fun `a file dropped mid-import is refused and the import goes on`() = runTest(dispatcher) {
        open()
        preview(qif("NEW PAYEE" to "-1.00"))
        vm.confirmImport()
        advanceUntilIdle()
        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)

        vm.previewDroppedFiles(listOf(dropped("other.qif", qif("Other" to "-2.00"))))
        advanceUntilIdle()

        assertEquals("Finish the current import before dropping another file.", state.error)
        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)
        assertEquals(listOf("NEW PAYEE"), state.previewTransactions.map { it.name })
    }

    @Test
    fun `a dropped file replaces the preview on screen and clears an earlier error`() = runTest(dispatcher) {
        open()
        vm.previewDroppedFiles(listOf(dropped("receipt.pdf")))
        advanceUntilIdle()
        preview(qif("First" to "-1.00"))

        vm.previewDroppedFiles(listOf(dropped("second.qif", qif("Second" to "-2.00"))))
        advanceUntilIdle()

        assertEquals(listOf("Second"), state.previewTransactions.map { it.name })
        assertNull(state.error)
    }

    @Test
    fun `skipping gives rows of an existing payee that payee's default category`() = runTest(dispatcher) {
        val fuel = category("Gas & Fuel")
        stack.payeeRepository.insertPayee(Payee(name = "Shell", defaultCategoryId = fuel))
        reviewOf("SHELL" to "-40.00", "Zoo" to "-5.00")

        vm.skipPayee()
        vm.skipPayee()
        advanceUntilIdle()

        assertEquals(listOf(fuel, null), stack.database.storedTransactions().map { it.categoryId })
    }

    @Test
    fun `skip all gives rows of existing payees their default category`() = runTest(dispatcher) {
        val fuel = category("Gas & Fuel")
        stack.payeeRepository.insertPayee(Payee(name = "Shell", defaultCategoryId = fuel))
        reviewOf("Shell" to "-40.00", "Zoo" to "-5.00")

        vm.skipAllPayees()
        advanceUntilIdle()

        assertEquals(listOf(fuel, null), stack.database.storedTransactions().map { it.categoryId })
        assertEquals(listOf("Shell", "Zoo"), stack.database.payeeNames())
    }
}
