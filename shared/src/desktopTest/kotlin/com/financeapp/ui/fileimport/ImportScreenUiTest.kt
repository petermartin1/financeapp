package com.financeapp.ui.fileimport

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MatchType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeAlias
import com.financeapp.test.ImportTestStack
import com.financeapp.test.InvestmentOfxSamples
import kotlinx.coroutines.flow.first
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.storedTransactions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import org.junit.Rule
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The import screen over a real ImportViewModel, repositories and H2. The repositories run on IO, so
 * each step waits for the resulting UI/database state.
 */
@OptIn(ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ImportScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var stack: ImportTestStack
    private lateinit var vm: ImportViewModel
    private var fileContent = ""
    private var backPressed = 0
    private var accountId = 0L

    // Tests run headless, where there is no Swing main dispatcher: the view model gets its own thread.
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(mainThread)
        stack = ImportTestStack(createTestDatabase(), Dispatchers.IO)
        accountId = runBlocking { stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Everyday Checking")) }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetTestMain()
        mainThread.close()
    }

    private fun open() {
        vm = ImportViewModel(
            stack.importRepository, stack.accountRepository, stack.payeeRepository, stack.categoryRepository,
            stack.tagRepository, stack.payeeMatcher, CategoryPredictionService(CategoryModelStore({ emptyList() })),
            stack.csvLayoutRepository
        )
        compose.setContent {
            MaterialTheme {
                ImportScreen(viewModel = vm, onBack = { backPressed++ }, onPickFile = { deliver -> deliver(fileContent) })
            }
        }
        compose.waitUntil(UI_WAIT_MS) { vm.uiState.value.accounts.isNotEmpty() }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun chooseAccount() {
        compose.onNodeWithText("Select an account").performClick()
        compose.onNodeWithText("Everyday Checking").performClick()
    }

    private fun chooseFormat(name: String) {
        compose.onNodeWithText(vm.uiState.value.selectedFormat.displayName).performClick()
        compose.onNodeWithText(name).performClick()
    }

    private fun qif(vararg rows: String) = "!Type:Bank\n" + rows.joinToString("")

    private fun pickFile(content: String) {
        fileContent = content
        compose.onNodeWithText("Select File to Preview").performClick()
    }

    private fun remember(raw: String, payeeId: Long, categoryId: Long? = null) = runBlocking {
        stack.payeeMatchingRepository.batchInsertAliases(listOf(PayeeAlias(
            aliasName = raw, canonicalPayeeId = payeeId, matchType = MatchType.MANUAL, confidence = null,
            preferredCategoryId = categoryId, createdAt = Instant.fromEpochMilliseconds(0)
        )))
    }

    @Test
    fun `a file can only be chosen once an account is selected`() {
        open()
        compose.onNodeWithText("Select File to Preview").assertIsNotEnabled()

        chooseAccount()

        compose.onNodeWithText("Select File to Preview").assertIsEnabled()
        assertEquals("Everyday Checking", vm.uiState.value.accounts.single { it.id == vm.uiState.value.selectedAccountId }.name)
    }

    @Test
    fun `the preview lists each row with its signed amount in dollars`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")

        pickFile(qif("D01/15/2024\nT-1,234.56\nPRent\n^\n", "D01/16/2024\nT0.01\nPInterest\n^\n"))
        waitForText("Preview (2 transactions)")

        compose.onNodeWithText("-$1,234.56").assertIsDisplayed()
        compose.onNodeWithText("$0.01").assertIsDisplayed()
        compose.onNodeWithText("2024-01-15").assertIsDisplayed()
        compose.onNodeWithText("Import 2").assertIsDisplayed()
    }

    @Test
    fun `a statement in another currency is explained and cannot be imported`() {
        open()
        chooseAccount() // OFX/QFX is the default format

        pickFile(
            "<OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>EUR<BANKACCTFROM><BANKID>1<ACCTID>5551234<ACCTTYPE>CHECKING" +
                "</BANKACCTFROM><BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240115<TRNAMT>-9.50<FITID>E1<NAME>CAFE" +
                "</STMTTRN></BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>"
        )
        waitForText("Import 1")

        compose.onNodeWithText(vm.uiState.value.currencyMismatchError!!).assertIsDisplayed()
        compose.onNodeWithText("Import 1").assertIsNotEnabled()
    }

    @Test
    fun `unreadable rows are announced before importing`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")

        pickFile(qif("D01/15/2024\nT-5.00\nPGood\n^\n", "D13/40/2024\nT-5.00\nPBad\n^\n"))

        waitForText("1 row(s) in this file couldn't be read (bad date or amount) and will be skipped.")
    }

    @Test
    fun `split lines are previewed under their transaction with the category they will get`() {
        runBlocking { stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE)) }
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")

        pickFile(qif("D01/15/2024\nT-30.00\nPTarget\nSGroceries\nEfood\n$-20.00\nSUnknownCat\n$-10.00\n^\n"))
        waitForText("Preview (1 transactions)")

        compose.onNodeWithText("Groceries — food").assertIsDisplayed()
        compose.onNodeWithText("-$20.00").assertIsDisplayed()
        compose.onNodeWithText("Uncategorized").assertIsDisplayed()
        compose.onNodeWithText("-$10.00").assertIsDisplayed()
    }

    @Test
    fun `importing remembered payees writes the rows and shows the summary`() {
        val kroger = runBlocking { stack.payeeRepository.insertPayee(Payee(name = "Kroger")) }
        remember("KROGER #5", kroger)
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif("D01/15/2024\nT-87.65\nPKROGER #5\n^\n", "D01/22/2024\nT-12.35\nPKROGER #5\n^\n"))
        waitForText("Import 2")

        compose.onNodeWithText("Import 2").performClick()
        waitForText("Import Complete")

        compose.onNodeWithText("2 imported, 0 duplicates skipped").assertIsDisplayed()
        assertEquals(listOf(-8765L, -1235L), stack.database.storedTransactions().map { it.amount })
        assertEquals(listOf("Kroger", "Kroger"), stack.database.storedTransactions().map { it.payeeName })
    }

    @Test
    fun `a row matched to an entry posted by Enter due is reported as matched, not imported`() {
        val kroger = runBlocking { stack.payeeRepository.insertPayee(Payee(name = "Kroger")) }
        remember("KROGER #5", kroger)
        runBlocking {
            val now = kotlin.time.Clock.System.now()
            stack.transactionRepository.insertTransaction(
                com.financeapp.domain.model.Transaction(
                    accountId = accountId, date = kotlinx.datetime.LocalDate(2024, 1, 14), amount = -8765,
                    payeeId = kroger, importId = "SCHEDULED_1_0", createdAt = now, updatedAt = now
                )
            )
        }
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif("D01/15/2024\nT-87.65\nPKROGER #5\n^\n"))
        waitForText("Import 1")

        compose.onNodeWithText("Import 1").performClick()
        waitForText("Import Complete")

        compose.onNodeWithText("0 imported, 0 duplicates skipped, 1 matched to scheduled entries").assertIsDisplayed()
        compose.onNodeWithText("Kroger: scheduled -$87.65 on Jan 14, 2024, bank -$87.65 on Jan 15, 2024").assertIsDisplayed()
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `QIF transfers are linked and the summary says which accounts could not be`() {
        val savings = runBlocking { stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Savings")) }
        val bank = runBlocking { stack.payeeRepository.insertPayee(Payee(name = "Bank")) }
        remember("TRANSFER", bank)
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif(
            "D01/15/2024\nT-500.00\nPTRANSFER\nL[Savings]\n^\n",
            "D01/16/2024\nT-20.00\nPTRANSFER\nL[Brokerage]\n^\n"
        ))
        waitForText("Import 2")

        compose.onNodeWithText("Import 2").performClick()
        waitForText("Import Complete")

        compose.onNodeWithText("Transfers: 0 matched to an existing entry, 1 created in the other account").assertIsDisplayed()
        compose.onNodeWithText("1 transfer to unknown account 'Brokerage' left uncategorized").assertIsDisplayed()
        assertEquals(listOf(50_000L), stack.database.storedTransactions().filter { it.accountId == savings }.map { it.amount })
    }

    @Test
    fun `importing a file again reports the duplicates and the unreadable rows`() {
        val kroger = runBlocking { stack.payeeRepository.insertPayee(Payee(name = "Kroger")) }
        remember("KROGER", kroger)
        val content = qif("D01/15/2024\nT-1.00\nPKROGER\n^\n", "D02/30/2024\nT-1.00\nPKROGER\n^\n")
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(content)
        waitForText("Import 1")
        compose.onNodeWithText("Import 1").performClick()
        waitForText("Import Complete")

        pickFile(content)
        waitForText("Import 1")
        compose.onNodeWithText("Import 1").performClick()
        waitForText("0 imported, 1 duplicates skipped")

        compose.onNodeWithText("1 errors").assertIsDisplayed()
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `an unknown payee is reviewed in the mapping dialog before import`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif("D01/15/2024\nT-6.50\nPCORNER DELI\n^\n"))
        waitForText("Import 1")

        compose.onNodeWithText("Import 1").performClick()
        waitForText("Payee Mapping")
        compose.onNodeWithText("Import").performClick()
        waitForText("Import Complete")

        assertEquals("CORNER DELI", stack.database.storedTransactions().single().payeeName)
    }

    @Test
    fun `cancelling the mapping dialog imports nothing`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif("D01/15/2024\nT-6.50\nPCORNER DELI\n^\n"))
        waitForText("Import 1")
        compose.onNodeWithText("Import 1").performClick()
        waitForText("Payee Mapping")

        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Import 1").assertIsDisplayed()
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `a file that cannot be read shows the reason`() {
        open()
        chooseAccount()

        pickFile("this is not OFX")

        waitForText("Couldn't read this OFX/QFX file. No <OFX> tag found")
    }

    @Test
    fun `back from a preview returns to file selection instead of leaving`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif("D01/15/2024\nT-1.00\nPA\n^\n"))
        waitForText("Import 1")

        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Select File to Preview").assertIsDisplayed()
        assertEquals(0, backPressed)

        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backPressed)
    }

    @Test
    fun `the cancel button discards the preview`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")
        pickFile(qif("D01/15/2024\nT-1.00\nPA\n^\n"))
        waitForText("Import 1")

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Select File to Preview").assertIsDisplayed()
        assertEquals(emptyList(), vm.uiState.value.previewTransactions)
    }

    @Test
    fun `a CSV is mapped from its header row with a live preview of the signs`() {
        open()
        chooseAccount()
        chooseFormat("CSV (choose columns)")
        pickFile("Transaction Date,Post Date,Description,Category,Type,Amount,Memo\n01/15/2024,01/16/2024,KROGER,Groceries,Sale,-12.34,\n")
        waitForText("First rows as they will import:")
        compose.onNodeWithText("Purchases should show as negative.").assertExists()
        compose.onNode(hasText("Amount") and hasText("Amount — e.g. -12.34")).assertExists()
        assertEquals(listOf(-1234L), vm.uiState.value.previewTransactions.map { it.amount })

        compose.onNode(isToggleable() and hasAnySibling(hasText("Flip signs"))).performScrollTo().performClick()
        compose.waitUntil(UI_WAIT_MS) { vm.uiState.value.previewTransactions.map { it.amount } == listOf(1234L) }
    }

    @Test
    fun `a CSV without a header row is mapped by choosing each column`() {
        open()
        chooseAccount()
        chooseFormat("CSV (choose columns)")
        pickFile("Gym,31/01/2024,25.00\n")
        waitForText("Choose the column for: Date, Description, Amount.")

        chooseColumn("Date", "Column 2 — e.g. 31/01/2024")
        chooseColumn("Description", "Column 1 — e.g. Gym")
        chooseColumn("Amount", "Column 3 — e.g. 25.00")

        waitForText("First rows as they will import:")
        compose.onNode(hasText("Date format") and hasText("DD/MM/YYYY")).assertExists() // detected from the column
        assertEquals("2024-01-31", vm.uiState.value.previewTransactions.single().date.toString())
        compose.onNode(hasText("Import 1")).performScrollTo().assertIsEnabled()
    }

    private fun chooseColumn(field: String, option: String) {
        compose.onNode(hasText(field) and hasText("Choose a column")).performScrollTo().performClick()
        compose.onNodeWithText(option).performClick()
        compose.waitForIdle()
    }

    @Test
    fun `a file with two accounts asks which one to import and previews only that one`() {
        open()
        chooseAccount()
        chooseFormat("QIF (Quicken)")

        pickFile(
            "!Account\nNChecking\nTBank\n^\n!Type:Bank\nD01/15/2024\nT-4.50\nPCoffee\n^\n" +
                "!Account\nNSavings\nTBank\n^\n!Type:Bank\nD01/16/2024\nT100.00\nPInterest\n^\nD01/17/2024\nT1.00\nPBonus\n^\n"
        )
        waitForText("This file has 2 accounts. Choose the one to import into Everyday Checking:")

        compose.onNodeWithText("Savings (2 transactions)").performClick()
        waitForText("Preview (2 transactions)")
        compose.onNodeWithText("Interest").assertIsDisplayed()
        assertEquals(emptyList(), compose.onAllNodes(hasText("Coffee")).fetchSemanticsNodes())
    }

    @Test
    fun `a brokerage statement previews its trades and imports them into holdings`() {
        open()
        chooseAccount()

        pickFile(InvestmentOfxSamples.statement(
            InvestmentOfxSamples.buy("B1", "20240105", InvestmentOfxSamples.AAPL, "10", "150.00", "-1501.00") +
                InvestmentOfxSamples.income("I1", "20240315", InvestmentOfxSamples.AAPL, "DIV", "12.34")
        ))
        waitForText("Preview (2 transactions)")

        compose.onNodeWithText("Buy 10 AAPL").assertIsDisplayed()
        compose.onNodeWithText("-$1,501.00").assertIsDisplayed()
        compose.onNodeWithText("Dividend AAPL").assertIsDisplayed()

        compose.onNodeWithText("Import 2").performClick()
        waitForText("Import Complete")

        compose.onNodeWithText("2 imported, 0 duplicates skipped").assertIsDisplayed()
        val holding = runBlocking { stack.investmentRepository.getHoldingsByAccount(accountId).first() }.single()
        assertEquals("AAPL", holding.symbol)
        assertEquals(10.0, holding.shares)
    }

    @Test
    fun `a file dropped onto the window is previewed in the format of its extension`() {
        open()
        chooseAccount()
        compose.onNodeWithText("Or drop an .ofx, .qfx, .qif or .csv file anywhere on the window.").assertExists()
        val dropped = java.io.File.createTempFile("dropped", ".qif").apply {
            writeText(qif("D01/15/2024\nT-42.00\nPCorner Store\n^\n"))
            deleteOnExit()
        }

        vm.previewDroppedFiles(listOf(dropped))
        waitForText("Preview (1 transactions)")

        compose.onNodeWithText("QIF (Quicken)").assertIsDisplayed()
        compose.onNodeWithText("Corner Store").assertIsDisplayed()
        compose.onNodeWithText("-$42.00").assertIsDisplayed()
    }
}
