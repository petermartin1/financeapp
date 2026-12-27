package com.financeapp.ui.fileimport

import com.financeapp.data.fileimport.FileOutcome
import com.financeapp.data.fileimport.fileFingerprint
import com.financeapp.data.repository.ImportedFileRepositoryImpl
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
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
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Files opened from the watched folder: which account is filled in, and what is remembered afterwards. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModelWatchedFileTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var stack: ImportTestStack
    private lateinit var files: ImportedFileRepositoryImpl
    private lateinit var vm: ImportViewModel
    private lateinit var dir: File
    private var checking = 0L
    private var savings = 0L
    private val state get() = vm.uiState.value

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        dir = kotlin.io.path.createTempDirectory("watched").toFile()
        stack = ImportTestStack(createTestDatabase(), dispatcher)
        files = ImportedFileRepositoryImpl(stack.database, dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetTestMain()
        dir.deleteRecursively()
    }

    private suspend fun TestScope.open(savingsNumber: String? = null) {
        checking = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Checking").copy(accountNumber = null))
        savings = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Savings").copy(accountNumber = savingsNumber))
        vm = ImportViewModel(
            stack.importRepository, stack.accountRepository, stack.payeeRepository, stack.categoryRepository, stack.tagRepository,
            stack.payeeMatcher, CategoryPredictionService(CategoryModelStore({ emptyList() })), stack.csvLayoutRepository,
            fileDispatcher = dispatcher, importedFiles = files
        )
        advanceUntilIdle()
        vm.selectAccount(checking) // left over from an earlier import
    }

    private fun statement(number: String, id: String) =
        "<BANKACCTFROM><ACCTID>$number</BANKACCTFROM><BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240115" +
            "<TRNAMT>-42.10<FITID>$id<NAME>SHOP</STMTTRN></BANKTRANLIST>"
    private fun ofx(number: String, id: String) = "<OFX>${statement(number, id)}</OFX>"
    private fun twoAccounts() = "<OFX><BANKMSGSRSV1>" + listOf("11112222" to "A1", "33334444" to "B1").joinToString("") { (n, id) ->
        "<STMTTRNRS><STMTRS>${statement(n, id)}</STMTRS></STMTTRNRS>"
    } + "</BANKMSGSRSV1></OFX>"
    private val csv = "Date,Amount,Description\n01/15/2024,-5.00,Coffee\n"

    private fun TestScope.openWatched(name: String, content: String) {
        vm.previewWatchedFile(File(dir, name).apply { writeText(content) })
        advanceUntilIdle()
    }

    private fun TestScope.import() {
        vm.confirmImport()
        advanceUntilIdle()
        if (state.payeeMappingStep == PayeeMappingStep.Reviewing) vm.skipAllPayees()
        advanceUntilIdle()
    }

    private suspend fun outcome(content: String) = files.records()[fileFingerprint(content)]?.outcome

    @Test
    fun `a file of an unknown account has no account filled in and can't be imported until one is chosen`() = runTest(dispatcher) {
        open()
        openWatched("a.ofx", ofx("99998888", "A"))
        assertNull(state.selectedAccountId)
        assertEquals(1, state.previewTransactions.size)

        import()

        assertEquals("Choose the account to import into.", state.error)
        assertEquals(PayeeMappingStep.None, state.payeeMappingStep)
        assertNull(outcome(ofx("99998888", "A")))
        assertEquals(1, state.previewTransactions.size)
    }

    @Test
    fun `the account is filled in from the account's own number`() = runTest(dispatcher) {
        open(savingsNumber = "xxxx-8888")
        openWatched("a.ofx", ofx("99998888", "A"))
        assertEquals(savings, state.selectedAccountId)
    }

    @Test
    fun `two accounts with the same ending aren't guessed between`() = runTest(dispatcher) {
        open(savingsNumber = "xxxx-8888")
        stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Third").copy(accountNumber = "1234-8888"))
        advanceUntilIdle()
        openWatched("a.ofx", ofx("99998888", "A"))
        assertNull(state.selectedAccountId)
    }

    @Test
    fun `the next statement of an account goes to where the last one went, and the file is done`() = runTest(dispatcher) {
        open()
        openWatched("a.ofx", ofx("99998888", "A"))
        vm.selectAccount(savings)
        import()
        assertEquals(FileOutcome.IMPORTED, outcome(ofx("99998888", "A")))
        assertEquals(listOf(savings), stack.database.storedTransactions().map { it.accountId })
        vm.selectAccount(checking)

        openWatched("b.ofx", ofx("99998888", "B"))

        assertEquals(savings, state.selectedAccountId)
    }

    @Test
    fun `a csv is recognized by its name only when the name tells accounts apart`() = runTest(dispatcher) {
        open()
        for (name in listOf("Card1234_20240131.csv", "transactions.csv")) {
            openWatched(name, csv + "01/16/2024,-1.00,$name\n")
            assertNull(state.selectedAccountId, name)
            vm.selectAccount(savings)
            advanceUntilIdle()
            import()
        }
        vm.selectAccount(checking)

        openWatched("transactions.csv", csv)
        assertNull(state.selectedAccountId)
        openWatched("Card1234_20240229.csv", csv)
        assertEquals(savings, state.selectedAccountId)
        assertEquals(true, state.csvMapping?.confirmed)
    }

    @Test
    fun `cancelling the preview leaves the file undecided`() = runTest(dispatcher) {
        open(savingsNumber = "8888")
        openWatched("a.ofx", ofx("99998888", "A"))
        vm.cancelPreview()
        advanceUntilIdle()
        assertNull(outcome(ofx("99998888", "A")))
    }

    @Test
    fun `a file with two accounts is done after both`() = runTest(dispatcher) {
        open()
        for ((index, account) in listOf(0 to checking, 1 to savings)) {
            openWatched("both.ofx", twoAccounts())
            assertNull(state.selectedAccountId)
            assertEquals(2, state.previewSections.size)
            vm.selectSection(index)
            vm.selectAccount(account)
            import()
            assertEquals(if (index == 0) FileOutcome.PARTIAL else FileOutcome.IMPORTED, outcome(twoAccounts()))
        }
    }

    @Test
    fun `a file chosen by hand counts as imported too`() = runTest(dispatcher) {
        open()
        vm.selectFormat(ImportFormat.OFX_QFX)
        vm.previewFile(ofx("99998888", "A"))
        advanceUntilIdle()
        import()
        assertEquals(FileOutcome.IMPORTED, outcome(ofx("99998888", "A")))
    }

    @Test
    fun `a watched file waits for the import under way`() = runTest(dispatcher) {
        open()
        vm.previewFile(ofx("1", "A"))
        advanceUntilIdle()
        vm.confirmImport()
        advanceUntilIdle()
        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)

        openWatched("b.ofx", ofx("99998888", "B"))

        assertEquals("Finish the current import before opening another file.", state.error)
        assertEquals(checking, state.selectedAccountId)
        assertEquals(PayeeMappingStep.Reviewing, state.payeeMappingStep)
    }

    @Test
    fun `a watched file that is gone is reported`() = runTest(dispatcher) {
        open()
        vm.previewWatchedFile(File(dir, "gone.csv"))
        advanceUntilIdle()
        assertTrue(state.error!!.startsWith("Couldn't read gone.csv"), state.error)
    }
}
