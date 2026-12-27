package com.financeapp.data.fileimport

import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeMapping
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.storedTransactions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

/**
 * TODO 0.3: an entry posted by "Enter due" (importId SCHEDULED_…) and the bank's row for the same
 * payment must end up as ONE transaction, whichever import path brings the bank row in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportScheduledMatchTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var stack: ImportTestStack
    private val repo get() = stack.importRepository

    @BeforeTest
    fun setup() {
        stack = ImportTestStack(createTestDatabase(), dispatcher)
    }

    private suspend fun account() = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))

    private suspend fun rentCategory() =
        stack.categoryRepository.insertCategory(Category(name = "Rent", type = CategoryType.EXPENSE))

    /** What "Enter due" writes for one occurrence of a schedule. */
    private suspend fun schedulePosted(acct: Long, payeeId: Long, amount: Long, date: LocalDate, categoryId: Long? = null): Long {
        val now = Clock.System.now()
        return stack.transactionRepository.insertTransaction(
            Transaction(
                accountId = acct, date = date, amount = amount, payeeId = payeeId, categoryId = categoryId,
                memo = "Monthly rent", importId = "SCHEDULED_7_" + date.toEpochDays(), createdAt = now, updatedAt = now
            )
        )
    }

    private fun ofx(vararg trns: String) = """
        <OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>USD
        <BANKACCTFROM><BANKID>1<ACCTID>999<ACCTTYPE>CHECKING</BANKACCTFROM>
        <BANKTRANLIST>${trns.joinToString("")}</BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
    """.trimIndent()

    private fun trn(fitId: String, amount: String, name: String, date: String) =
        "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>$date<TRNAMT>$amount<FITID>$fitId<NAME>$name</STMTTRN>"

    @Test
    fun `a bank row for rent already posted by Enter due replaces it instead of doubling it`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "LANDLORD"))
        val rent = rentCategory()
        val posted = schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1), rent)

        val summary = repo.importOfxFile(ofx(trn("BANK1", "-4000.00", "LANDLORD", "20240105")), acct).getOrThrow()

        val rows = stack.database.storedTransactions()
        assertEquals(1, rows.size, "the rent must be recorded once, not twice")
        val row = rows.single()
        assertEquals(posted, row.id, "the schedule-posted entry is kept, not replaced by a new row")
        assertEquals(-4_000_00, row.amount)
        assertEquals("BANK1", row.importId, "the bank's fitId is recorded so a re-import is a duplicate")
        assertEquals(true, stack.transactionRepository.getTransactionById(posted)!!.isCleared, "the bank has it, so it is cleared")
        assertEquals(rent, row.categoryId, "the user's category from the schedule is kept")
        assertEquals(1, summary.matchedScheduled)
        assertEquals(
            listOf(ScheduledMerge(posted, "LANDLORD", LocalDate(2024, 1, 1), -4_000_00, LocalDate(2024, 1, 5), -4_000_00)),
            summary.merges,
            "the summary says which entry the bank row was merged into"
        )
        assertEquals(0, summary.imported)
        assertEquals(LocalDate(2024, 1, 5), stack.transactionRepository.getTransactionById(posted)!!.date,
            "the bank's posting date wins")

        val again = repo.importOfxFile(ofx(trn("BANK1", "-4000.00", "LANDLORD", "20240105")), acct).getOrThrow()
        assertEquals(1, again.duplicates)
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `the bank's amount wins when it differs from the schedule within the tolerance`() = runTest {
        val acct = account()
        val power = stack.payeeRepository.insertPayee(Payee(name = "POWER CO"))
        schedulePosted(acct, power, -100_00, LocalDate(2024, 1, 10))

        val summary = repo.importOfxFile(ofx(trn("B1", "-110.00", "POWER CO", "20240112")), acct).getOrThrow()

        assertEquals(listOf(-110_00L), stack.database.storedTransactions().map { it.amount })
        val merge = summary.merges.single()
        assertEquals(-100_00L to -110_00L, merge.scheduledAmount to merge.bankAmount)
        assertEquals(LocalDate(2024, 1, 10) to LocalDate(2024, 1, 12), merge.scheduledDate to merge.bankDate)
    }

    @Test
    fun `a reviewed import (payee mappings) also matches the schedule-posted entry`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "Landlord"))
        val posted = schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1))
        val bankRow = ImportedTransaction("BANK1", LocalDate(2024, 1, 4), -4_000_00, "ACH LANDLORD LLC",
            memo = null, checkNumber = null, type = TransactionType.DEBIT)

        val summary = repo.importWithMappings(
            listOf(bankRow), acct,
            mapOf("ACH LANDLORD LLC" to PayeeMapping(importedName = "ACH LANDLORD LLC", resolvedPayeeId = landlord, createNew = false))
        ).getOrThrow()

        val rows = stack.database.storedTransactions()
        assertEquals(listOf(posted), rows.map { it.id })
        assertEquals("BANK1", rows.single().importId)
        assertEquals(1, summary.matchedScheduled)
        assertEquals(listOf("Landlord"), summary.merges.map { it.payeeName })
    }

    @Test
    fun `rows outside the window, of another payee, or beyond the tolerance are imported normally`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "LANDLORD"))
        schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1))

        val summary = repo.importOfxFile(
            ofx(
                trn("FAR", "-4000.00", "LANDLORD", "20240110"),   // 9 days later
                trn("OTHER", "-4000.00", "GROCER", "20240102"),   // another payee
                trn("BIG", "-5000.00", "LANDLORD", "20240102"),   // 25% more
                trn("REFUND", "4000.00", "LANDLORD", "20240102")  // opposite direction
            ),
            acct
        ).getOrThrow()

        assertEquals(4, summary.imported)
        assertEquals(0, summary.matchedScheduled)
        assertEquals(5, stack.database.storedTransactions().size)
    }

    @Test
    fun `one schedule-posted entry absorbs at most one bank row, the closest in date`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "LANDLORD"))
        val posted = schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1))

        val summary = repo.importOfxFile(
            ofx(trn("LATE", "-4000.00", "LANDLORD", "20240105"), trn("NEAR", "-4000.00", "LANDLORD", "20240102")),
            acct
        ).getOrThrow()

        assertEquals(1, summary.matchedScheduled)
        assertEquals(1, summary.imported)
        val rows = stack.database.storedTransactions()
        assertEquals(2, rows.size)
        assertEquals("NEAR", rows.single { it.id == posted }.importId)
    }

    @Test
    fun `an entry already matched to a bank row is not matched again`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "LANDLORD"))
        schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1))
        repo.importOfxFile(ofx(trn("BANK1", "-4000.00", "LANDLORD", "20240102")), acct).getOrThrow()

        val second = repo.importOfxFile(ofx(trn("BANK2", "-4000.00", "LANDLORD", "20240103")), acct).getOrThrow()

        assertEquals(1, second.imported)
        assertEquals(2, stack.database.storedTransactions().size)
    }

    @Test
    fun `a cleared QIF row marks the schedule-posted entry it merges into as cleared`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "LANDLORD"))
        schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1))

        val summary = repo.importQifFile("!Type:Bank\nD01/02/2024\nT-4000.00\nCX\nPLANDLORD\n^\n", acct).getOrThrow()

        assertEquals(1, summary.matchedScheduled)
        assertEquals(-4_000_00L, stack.accountRepository.getReconciledBalance(acct))
    }

    @Test
    fun `a split entry's lines follow the bank's amount`() = runTest {
        val acct = account()
        val power = stack.payeeRepository.insertPayee(Payee(name = "POWER CO"))
        val posted = schedulePosted(acct, power, -100_00, LocalDate(2024, 1, 10))
        stack.tagRepository.setSplitsForTransaction(posted, listOf(
            SplitItem(transactionId = posted, categoryId = rentCategory(), amount = -60_00),
            SplitItem(transactionId = posted, categoryId = null, amount = -40_00)
        ))

        val summary = repo.importOfxFile(ofx(trn("B1", "-104.21", "POWER CO", "20240112")), acct).getOrThrow()

        assertEquals(1, summary.matchedScheduled)
        assertEquals(listOf(-104_21L), stack.database.storedTransactions().map { it.amount })
        // 60/40 of 104.21, with the odd cent on the largest line.
        assertEquals(listOf(-62_53L, -41_68L), stack.tagRepository.getSplitsForTransaction(posted).map { it.amount })
    }

    @Test
    fun `a reconciled entry takes the bank row's id but keeps its date and amount`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "LANDLORD"))
        val posted = schedulePosted(acct, landlord, -4_000_00, LocalDate(2024, 1, 1))
        stack.transactionRepository.markTransactionReconciled(posted, true)

        repo.importOfxFile(ofx(trn("BANK1", "-4000.00", "LANDLORD", "20240105")), acct).getOrThrow()

        val row = stack.database.storedTransactions().single()
        assertEquals("BANK1", row.importId, "the payment isn't recorded twice")
        val stored = stack.transactionRepository.getTransactionById(posted)!!
        assertEquals(LocalDate(2024, 1, 1), stored.date)
        assertEquals(true, stored.isReconciled)
    }

    @Test
    fun `a reconciled entry is never given another amount`() = runTest {
        val acct = account()
        val power = stack.payeeRepository.insertPayee(Payee(name = "POWER CO"))
        val posted = schedulePosted(acct, power, -100_00, LocalDate(2024, 1, 10))
        stack.transactionRepository.markTransactionReconciled(posted, true)

        val summary = repo.importOfxFile(ofx(trn("B1", "-104.20", "POWER CO", "20240112")), acct).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(-100_00L, stack.transactionRepository.getTransactionById(posted)!!.amount)
    }

    /** A 1,649.10 loan payment (450.00 of it escrow) as "Enter due" records it; returns (checking, loan). */
    private suspend fun postedLoanPayment(date: LocalDate): Pair<Long, Long> {
        val acct = account()
        val loan = stack.accountRepository.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -200_000_00, LocalDate(2023, 1, 1)
        )
        val loans = LoanRepositoryImpl(stack.database, dispatcher)
        loans.saveTerms(LoanTerms(loan, 6_000, 1_199_10L, 1, escrowCents = 450_00))
        loans.recordScheduledPayment(loan, acct, date, "SCHEDULED_9_1")
        return acct to loan
    }

    @Test
    fun `the bank's debit for a loan payment already posted is merged into it`() = runTest {
        val (acct, loan) = postedLoanPayment(LocalDate(2024, 1, 1))
        val before = stack.accountRepository.getAccountBalance(loan)

        val summary = repo.importOfxFile(ofx(trn("BANK1", "-1649.10", "HOME LENDER", "20240103")), acct).getOrThrow()

        assertEquals(1, summary.matchedScheduled)
        val leg = stack.database.storedTransactions().single { it.accountId == acct }
        assertEquals("BANK1", leg.importId)
        assertEquals(before, stack.accountRepository.getAccountBalance(loan))
        val loanDates = stack.transactionRepository.getTransactionsByAccount(loan).first().filter { it.amount != -200_000_00L }.map { it.date }
        assertEquals(setOf(LocalDate(2024, 1, 3)), loanDates.toSet(), "both sides and the interest keep one date")
    }

    @Test
    fun `a bank debit of another amount is not taken for the loan payment`() = runTest {
        val (acct, _) = postedLoanPayment(LocalDate(2024, 1, 1))

        val summary = repo.importOfxFile(ofx(trn("BANK1", "-1650.00", "HARDWARE", "20240102")), acct).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(setOf(-1_649_10L, -1_650_00L),
            stack.database.storedTransactions().filter { it.accountId == acct }.map { it.amount }.toSet())
    }
}
