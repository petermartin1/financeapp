package com.financeapp.data.fileimport

import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.reporting.SimpleSpendingSource
import com.financeapp.domain.reporting.expandSpendingLines
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * QIF transfers ("L[Account]" and split lines "S[Account]") import as linked transfers (TODO 0.13):
 * matched to the other account's existing entry when there is one, else created there, and never
 * counted twice when the other account's own file is imported later.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QifTransferImportTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var stack: ImportTestStack
    private val repo get() = stack.importRepository

    @BeforeTest
    fun setup() {
        stack = ImportTestStack(createTestDatabase(), dispatcher)
    }

    private suspend fun account(name: String, currency: String = "USD") =
        stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = name, currency = currency))

    private fun qif(vararg records: String) = "!Type:Bank\n" + records.joinToString("")

    private fun record(date: String, amount: String, payee: String, category: String? = null, extra: String = "") =
        "D$date\nT$amount\nP$payee\n" + (category?.let { "L$it\n" } ?: "") + extra + "^\n"

    private data class Row(
        val id: Long,
        val accountId: Long,
        val date: LocalDate,
        val amount: Long,
        val categoryId: Long?,
        val transferId: Long?,
        val importId: String?,
        val memo: String?,
        val payeeId: Long?
    )

    private fun rows(): List<Row> = transaction(stack.database) {
        Transactions.selectAll().orderBy(Transactions.id).map {
            Row(
                id = it[Transactions.id].value.toLong(),
                accountId = it[Transactions.accountId].value.toLong(),
                date = it[Transactions.date].toCalendarDate(),
                amount = it[Transactions.amount],
                categoryId = it[Transactions.categoryId]?.value?.toLong(),
                transferId = it[Transactions.transferId]?.value?.toLong(),
                importId = it[Transactions.importId],
                memo = it[Transactions.memo],
                payeeId = it[Transactions.payeeId]?.value?.toLong()
            )
        }
    }

    private fun rowsIn(accountId: Long) = rows().filter { it.accountId == accountId }

    private suspend fun entry(accountId: Long, date: LocalDate, amount: Long, categoryId: Long? = null, importId: String? = null): Long {
        val now = Clock.System.now()
        return stack.transactionRepository.insertTransaction(
            Transaction(accountId = accountId, date = date, amount = amount, categoryId = categoryId,
                importId = importId, createdAt = now, updatedAt = now)
        )
    }

    private fun assertLinked(a: Row, b: Row) {
        assertEquals(b.id, a.transferId, "first leg links to the second")
        assertEquals(a.id, b.transferId, "second leg links back")
        assertEquals(-a.amount, b.amount)
        assertNull(a.categoryId)
        assertNull(b.categoryId)
    }

    // --- match an existing entry in the other account ---

    @Test
    fun `a transfer line is linked to the other account's unlinked opposite entry within the window`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val existing = entry(savings, LocalDate(2024, 1, 17), 50_000)

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "Transfer to Savings", "[Savings]")), checking).getOrThrow()

        val out = rowsIn(checking).single()
        val inn = rowsIn(savings).single()
        assertEquals(existing, inn.id)
        assertLinked(out, inn)
        assertEquals(LocalDate(2024, 1, 17), inn.date, "the matched entry keeps its own date")
        assertEquals(1, summary.imported)
        assertEquals(1, summary.transfersMatched)
        assertEquals(0, summary.transfersCreated)
    }

    @Test
    fun `the closest-dated entry is matched and one outside the window is not`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val far = entry(savings, LocalDate(2024, 1, 21), 50_000) // 6 days away
        val near = entry(savings, LocalDate(2024, 1, 13), 50_000) // 2 days away
        val nearer = entry(savings, LocalDate(2024, 1, 16), 50_000) // 1 day away

        repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        val out = rowsIn(checking).single()
        assertEquals(nearer, out.transferId)
        assertNull(rows().single { it.id == near }.transferId)
        assertNull(rows().single { it.id == far }.transferId)
    }

    @Test
    fun `an entry outside the window, of another amount or the same sign is not matched, so the other side is created`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        entry(savings, LocalDate(2024, 1, 21), 50_000) // 6 days
        entry(savings, LocalDate(2024, 1, 15), 50_001) // a cent off
        entry(savings, LocalDate(2024, 1, 15), -50_000) // same direction

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        assertEquals(1, summary.transfersCreated)
        assertEquals(0, summary.transfersMatched)
        assertEquals(4, rowsIn(savings).size)
        val out = rowsIn(checking).single()
        assertLinked(out, rows().single { it.id == out.transferId })
    }

    @Test
    fun `an entry with an income or expense category, split lines or an existing link is not matched`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val salary = stack.categoryRepository.insertCategory(Category(name = "Salary", type = CategoryType.INCOME))
        val categorized = entry(savings, LocalDate(2024, 1, 15), 50_000, categoryId = salary)
        val split = entry(savings, LocalDate(2024, 1, 15), 50_000)
        transaction(stack.database) {
            listOf(30_000L, 20_000L).forEach { amount ->
                SplitItems.insert { it[transactionId] = split.toInt(); it[SplitItems.amount] = amount }
            }
        }
        val other = account("Other")
        stack.transactionRepository.createTransfer(other, savings, 50_000, LocalDate(2024, 1, 15), null, "Other", "Savings")

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        assertEquals(1, summary.transfersCreated)
        assertEquals(salary, rows().single { it.id == categorized }.categoryId)
        assertNull(rows().single { it.id == categorized }.transferId)
        assertNull(rows().single { it.id == split }.transferId)
    }

    @Test
    fun `an uncategorized-transfer-typed entry is matched and left uncategorized like every transfer`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val xferCat = stack.categoryRepository.insertCategory(Category(name = "Transfers", type = CategoryType.TRANSFER))
        val existing = entry(savings, LocalDate(2024, 1, 15), 50_000, categoryId = xferCat)

        repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        assertLinked(rowsIn(checking).single(), rows().single { it.id == existing })
    }

    @Test
    fun `two equal transfers each claim their own entry`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val a = entry(savings, LocalDate(2024, 1, 15), 10_000)
        val b = entry(savings, LocalDate(2024, 1, 16), 10_000)

        val summary = repo.importQifFile(
            qif(record("01/15/2024", "-100.00", "Xfer", "[Savings]"), record("01/16/2024", "-100.00", "Xfer", "[Savings]")),
            checking
        ).getOrThrow()

        assertEquals(2, summary.transfersMatched)
        assertEquals(listOf(a, b), rowsIn(checking).map { it.transferId })
        assertEquals(2, rowsIn(savings).size)
    }

    // --- create the other side ---

    @Test
    fun `with nothing to match, the other account's side is created as a linked transfer`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")

        val summary = repo.importQifFile(
            qif(record("01/15/2024", "-500.00", "Transfer to Savings", "[Savings]", extra = "Mrainy day\n")), checking
        ).getOrThrow()

        val out = rowsIn(checking).single()
        val inn = rowsIn(savings).single()
        assertLinked(out, inn)
        assertEquals(50_000, inn.amount)
        assertEquals(LocalDate(2024, 1, 15), inn.date)
        assertEquals(out.payeeId, inn.payeeId)
        assertEquals("rainy day", inn.memo)
        assertNull(inn.importId, "the created side waits for the other account's own file to claim it")
        assertEquals(1, summary.imported)
        assertEquals(1, summary.transfersCreated)
        assertEquals(0, summary.transfersMatched)
    }

    @Test
    fun `an incoming transfer creates a withdrawal on the other side`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")

        repo.importQifFile(qif(record("01/15/2024", "250.00", "From Savings", "[Savings]")), checking).getOrThrow()

        assertLinked(rowsIn(checking).single(), rowsIn(savings).single())
        assertEquals(-25_000, rowsIn(savings).single().amount)
    }

    @Test
    fun `the account name matches case-insensitively, ignoring spaces and a class suffix`() = runTest {
        val checking = account("Checking")
        val savings = account(" Rainy Day Savings ")

        val summary = repo.importQifFile(qif(record("01/15/2024", "-5.00", "Xfer", "[rainy day SAVINGS ]/Home")), checking).getOrThrow()

        assertEquals(1, summary.transfersCreated)
        assertEquals(1, rowsIn(savings).size)
    }

    @Test
    fun `re-importing the same file links nothing twice`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val file = qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]"))

        repo.importQifFile(file, checking).getOrThrow()
        val again = repo.importQifFile(file, checking).getOrThrow()

        assertEquals(1, again.duplicates)
        assertEquals(0, again.transfersCreated + again.transfersMatched)
        assertEquals(2, rows().size)
    }

    // --- the other account's own file later ---

    @Test
    fun `importing the other account's own file later claims the created side instead of doubling it`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        val savingsFile = qif(record("01/15/2024", "500.00", "From Checking", "[Checking]"))
        val summary = repo.importQifFile(savingsFile, savings).getOrThrow()

        assertEquals(2, rows().size)
        val inn = rowsIn(savings).single()
        assertLinked(rowsIn(checking).single(), inn)
        assertTrue(inn.importId != null, "the claimed side now carries the file's id")
        assertEquals(0, summary.imported)
        assertEquals(1, summary.transfersMatched)
        assertEquals(0, summary.duplicates)

        val again = repo.importQifFile(savingsFile, savings).getOrThrow()
        assertEquals(1, again.duplicates)
        assertEquals(2, rows().size)
    }

    @Test
    fun `the other account's file a few days off still claims the created side`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        repo.importQifFile(qif(record("01/18/2024", "500.00", "From Checking", "[Checking]")), savings).getOrThrow()

        assertEquals(2, rows().size)
    }

    @Test
    fun `a hand-entered transfer is claimed by the imported row`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        stack.transactionRepository.createTransfer(checking, savings, 50_000, LocalDate(2024, 1, 14), null, "Checking", "Savings")

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        assertEquals(2, rows().size)
        assertEquals(1, summary.transfersMatched)
        assertEquals(0, summary.imported)
    }

    @Test
    fun `a transfer leg linked to a different account is not claimed`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val visa = account("Visa")
        stack.transactionRepository.createTransfer(checking, visa, 50_000, LocalDate(2024, 1, 15), null, "Checking", "Visa")

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "Xfer", "[Savings]")), checking).getOrThrow()

        assertEquals(1, summary.transfersCreated)
        assertEquals(4, rows().size)
    }

    @Test
    fun `the reverse order also ends with one transfer`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")

        repo.importQifFile(qif(record("01/15/2024", "500.00", "From Checking", "[Checking]")), savings).getOrThrow()
        repo.importQifFile(qif(record("01/15/2024", "-500.00", "To Savings", "[Savings]")), checking).getOrThrow()

        assertEquals(2, rows().size)
        assertLinked(rowsIn(checking).single(), rowsIn(savings).single())
    }

    @Test
    fun `a row imported uncategorized before the account existed is matched once it does`() = runTest {
        val savings = account("Savings")
        repo.importQifFile(qif(record("01/15/2024", "500.00", "From Checking", "[Checking]")), savings).getOrThrow()
        val checking = account("Checking")

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "To Savings", "[Savings]")), checking).getOrThrow()

        assertEquals(1, summary.transfersMatched)
        assertEquals(2, rows().size)
        assertLinked(rowsIn(checking).single(), rowsIn(savings).single())
    }

    // --- split lines ---

    @Test
    fun `a split transfer line becomes its own linked row and the rest keeps its category`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val groceries = stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))
        val file = qif(
            record("01/15/2024", "-100.00", "Paycheck day", extra = "SGroceries\n$-60.00\nS[Savings]\nEsave it\n$-40.00\n")
        )

        val summary = repo.importQifFile(file, checking).getOrThrow()

        val inChecking = rowsIn(checking)
        assertEquals(listOf(-6_000L, -4_000L), inChecking.map { it.amount })
        assertEquals(groceries, inChecking[0].categoryId)
        assertNull(inChecking[0].transferId)
        val inn = rowsIn(savings).single()
        assertLinked(inChecking[1], inn)
        assertEquals("save it", inChecking[1].memo)
        assertEquals(-10_000L, inChecking.sumOf { it.amount }, "the account still moves by the record's total")
        assertEquals(1, summary.imported)
        assertEquals(1, summary.transfersCreated)

        val again = repo.importQifFile(file, checking).getOrThrow()
        assertEquals(1, again.duplicates)
        assertEquals(0, again.imported)
        assertEquals(3, rows().size)
    }

    @Test
    fun `a record split only into transfers becomes one linked row per line`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        val visa = account("Visa")

        val summary = repo.importQifFile(
            qif(record("01/15/2024", "-100.00", "Move money", extra = "S[Savings]\n$-60.00\nS[Visa]\n$-40.00\n")), checking
        ).getOrThrow()

        assertEquals(listOf(-6_000L, -4_000L), rowsIn(checking).map { it.amount })
        assertEquals(listOf(6_000L), rowsIn(savings).map { it.amount })
        assertEquals(listOf(4_000L), rowsIn(visa).map { it.amount })
        assertEquals(2, summary.transfersCreated)
        assertEquals(1, summary.imported)
    }

    @Test
    fun `a lone split line to an account covering the whole amount is a plain transfer`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")

        repo.importQifFile(qif(record("01/15/2024", "-40.00", "Xfer", extra = "S[Savings]\n$-40.00\n")), checking).getOrThrow()

        assertLinked(rowsIn(checking).single(), rowsIn(savings).single())
    }

    @Test
    fun `a split line to an unknown account stays an uncategorized split line and is reported`() = runTest {
        val checking = account("Checking")
        stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))

        val summary = repo.importQifFile(
            qif(record("01/15/2024", "-100.00", "Mixed", extra = "SGroceries\n$-60.00\nS[Nowhere]\n$-40.00\n")), checking
        ).getOrThrow()

        val row = rows().single()
        assertEquals(-10_000, row.amount)
        assertEquals(listOf(UnlinkedTransfers("Nowhere", 1, UnlinkedTransferReason.UNKNOWN_ACCOUNT)), summary.unlinkedTransfers)
    }

    // --- not linked ---

    @Test
    fun `transfers to an unknown account stay uncategorized and are reported per account`() = runTest {
        val checking = account("Checking")

        val summary = repo.importQifFile(
            qif(
                record("01/15/2024", "-1.00", "A", "[Savings]"),
                record("01/16/2024", "-2.00", "B", "[savings]"),
                record("01/17/2024", "-3.00", "C", "[Brokerage]")
            ),
            checking
        ).getOrThrow()

        assertEquals(3, rows().size)
        assertTrue(rows().all { it.categoryId == null && it.transferId == null })
        assertEquals(
            listOf(
                UnlinkedTransfers("Savings", 2, UnlinkedTransferReason.UNKNOWN_ACCOUNT),
                UnlinkedTransfers("Brokerage", 1, UnlinkedTransferReason.UNKNOWN_ACCOUNT)
            ),
            summary.unlinkedTransfers
        )
        assertEquals(
            listOf(
                "2 transfers to unknown account 'Savings' left uncategorized",
                "1 transfer to unknown account 'Brokerage' left uncategorized"
            ),
            summary.transferNotes()
        )
    }

    @Test
    fun `a transfer to the account being imported into, an ambiguous name or another currency is not linked`() = runTest {
        val checking = account("Checking")
        account("Joint")
        account("joint")
        account("Euro Savings", currency = "EUR")

        val summary = repo.importQifFile(
            qif(
                record("01/15/2024", "-1.00", "A", "[Checking]"),
                record("01/16/2024", "-2.00", "B", "[Joint]"),
                record("01/17/2024", "-3.00", "C", "[Euro Savings]")
            ),
            checking
        ).getOrThrow()

        assertEquals(3, rows().size)
        assertTrue(rows().all { it.transferId == null && it.categoryId == null })
        assertEquals(
            listOf(
                UnlinkedTransfers("Checking", 1, UnlinkedTransferReason.SAME_ACCOUNT),
                UnlinkedTransfers("Joint", 1, UnlinkedTransferReason.AMBIGUOUS_ACCOUNT),
                UnlinkedTransfers("Euro Savings", 1, UnlinkedTransferReason.DIFFERENT_CURRENCY)
            ),
            summary.unlinkedTransfers
        )
        assertEquals(3, summary.transferNotes().size)
    }

    @Test
    fun `a duplicate file does not report its unknown transfers again`() = runTest {
        val checking = account("Checking")
        val file = qif(record("01/15/2024", "-1.00", "A", "[Savings]"))
        repo.importQifFile(file, checking).getOrThrow()

        val again = repo.importQifFile(file, checking).getOrThrow()

        assertEquals(emptyList(), again.unlinkedTransfers)
    }

    // --- reporting ---

    @Test
    fun `imported transfers count as neither income nor expense`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        entry(savings, LocalDate(2024, 1, 16), 10_000)
        repo.importQifFile(
            qif(record("01/15/2024", "-100.00", "Xfer", "[Savings]"), record("01/15/2024", "-30.00", "Xfer", "[Savings]")),
            checking
        ).getOrThrow()

        val lines = expandSpendingLines(rows().map { SimpleSpendingSource(it.id, it.categoryId, it.amount, it.transferId) }, emptyMap())

        assertEquals(4, rows().size)
        assertEquals(emptyList(), lines)
    }

    @Test
    fun `the summary lists matched and created transfers`() {
        val summary = ImportSummary(totalInFile = 3, imported = 3, duplicates = 0, errors = 0, transfersMatched = 1, transfersCreated = 2)
        assertEquals(listOf("Transfers: 1 matched to an existing entry, 2 created in the other account"), summary.transferNotes())
        assertEquals(emptyList(), ImportSummary(1, 1, 0, 0).transferNotes())
    }

    @Test
    fun `unlinked transfer reasons read plainly`() {
        val summary = ImportSummary(
            totalInFile = 3, imported = 3, duplicates = 0, errors = 0,
            unlinkedTransfers = listOf(
                UnlinkedTransfers("Checking", 1, UnlinkedTransferReason.SAME_ACCOUNT),
                UnlinkedTransfers("Joint", 2, UnlinkedTransferReason.AMBIGUOUS_ACCOUNT),
                UnlinkedTransfers("Euro", 1, UnlinkedTransferReason.DIFFERENT_CURRENCY)
            )
        )
        assertEquals(
            listOf(
                "1 transfer to 'Checking' left uncategorized: it names the account being imported into",
                "2 transfers to 'Joint' left uncategorized: more than one account has that name",
                "1 transfer to 'Euro' left uncategorized: that account is in another currency"
            ),
            summary.transferNotes()
        )
    }

    // --- brokerage trades and cleared marks ---

    @Test
    fun `a stock purchase or sale is never taken for the other side of a transfer`() = runTest {
        val checking = account("Checking")
        val brokerage = account("Brokerage")
        repo.importQifFile(
            "!Type:Invst\nD01/02/2024\nNShrsIn\nYAAPL\nQ20\nT2000.00\n^\nD01/16/2024\nNSell\nYAAPL\nQ1\nT500.00\n^\n" +
                "D01/16/2024\nNMiscInc\nT300.00\n^\n",
            brokerage
        ).getOrThrow()
        val before = rowsIn(brokerage)

        val summary = repo.importQifFile(
            qif(record("01/15/2024", "-500.00", "To broker", "[Brokerage]"), record("01/15/2024", "-300.00", "To broker", "[Brokerage]")), checking
        ).getOrThrow()

        assertEquals(0, summary.transfersMatched)
        assertEquals(2, summary.transfersCreated)
        assertEquals(before, rowsIn(brokerage).take(before.size))
    }

    @Test
    fun `a brokerage's own cash deposit is still matched`() = runTest {
        val checking = account("Checking")
        val brokerage = account("Brokerage")
        repo.importQifFile("!Type:Invst\nD01/16/2024\nNXIn\nT500.00\n^\n", brokerage).getOrThrow()

        val summary = repo.importQifFile(qif(record("01/15/2024", "-500.00", "To broker", "[Brokerage]")), checking).getOrThrow()

        assertEquals(1, summary.transfersMatched)
        assertLinked(rowsIn(checking).single(), rowsIn(brokerage).single())
    }

    @Test
    fun `a recorded transfer side takes the cleared mark of the row that claims it`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        repo.importQifFile(qif(record("01/15/2024", "-500.00", "To Savings", "[Savings]")), checking).getOrThrow()
        assertEquals(0L, stack.accountRepository.getClearedBalance(savings))

        repo.importQifFile(qif(record("01/16/2024", "500.00", "From Checking", "[Checking]", extra = "CX\n")), savings).getOrThrow()

        assertEquals(50_000L, stack.accountRepository.getReconciledBalance(savings))
        assertEquals(1, rowsIn(savings).size)
    }
}
