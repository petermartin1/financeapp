package com.financeapp.data.repository

import com.financeapp.db.schema.LotSales
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.testDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Editing a transaction's amount (TODO 0.44c): the row keeps its id, a reconciled row drops to
 * cleared-but-not-reconciled, a transfer's other side follows, splits must still add up, and the
 * cash side of an investment trade stays locked. Every rule applies in one DB transaction.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionAmountEditTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private val dispatcher = UnconfinedTestDispatcher()
    private var checking = 0L
    private var savings = 0L

    @BeforeTest
    fun setup() = runBlocking<Unit> {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        savings = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings", type = AccountType.SAVINGS))
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun insert(
        amount: Long = -5_000,
        account: Long = checking,
        cleared: Boolean = false,
        reconciled: Boolean = false,
        type: String? = null,
        importId: String? = null
    ): Long = transactions.insertTransaction(
        TestDataFactory.createTestTransaction(
            accountId = account, amount = amount, isCleared = cleared, isReconciled = reconciled,
            transactionType = type, importId = importId, date = testDate(2024, 3, 10)
        )
    )

    private suspend fun get(id: Long): Transaction = assertNotNull(transactions.getTransactionById(id))

    /** Saves [id] with a new [amount] through the edit dialog's path. */
    private suspend fun saveAmount(id: Long, amount: Long, splits: List<SplitItem>? = null) {
        val row = get(id)
        transactions.saveTransactionEdit(row.copy(amount = amount), emptyList(), splits)
    }

    /** Checking -> Savings transfer of $500; returns (checking leg, savings leg). */
    private suspend fun transfer(outReconciled: Boolean = false, inReconciled: Boolean = false): Pair<Long, Long> {
        val (out, inn) = transactions.createTransfer(
            checking, savings, 50_000, testDate(2024, 3, 10), null, "Checking", "Savings"
        )
        if (outReconciled) transactions.markTransactionReconciled(out, true)
        if (inReconciled) transactions.markTransactionReconciled(inn, true)
        return out to inn
    }

    private suspend fun splits(id: Long) = transactions.getSplitsByTransactionIds(listOf(id))[id].orEmpty()

    // --- plain rows ---

    @Test
    fun aNewAmountIsSavedOnTheSameRow() = runBlocking<Unit> {
        val id = insert(amount = -5_000)

        saveAmount(id, -7_525)

        val row = get(id)
        assertEquals(-7_525, row.amount)
        assertEquals(id, row.id)
        assertFalse(row.isCleared)
        assertFalse(row.isReconciled)
    }

    @Test
    fun aClearedRowStaysClearedWhenItsAmountChanges() = runBlocking<Unit> {
        val id = insert(cleared = true)

        saveAmount(id, -6_000)

        assertTrue(get(id).isCleared)
        assertFalse(get(id).isReconciled)
    }

    @Test
    fun anImportedRowKeepsItsImportIdWhenItsAmountChanges() = runBlocking<Unit> {
        val id = insert(importId = "FITID-1", type = "DEBIT")

        saveAmount(id, -1_000)

        assertEquals("FITID-1", get(id).importId)
        assertEquals(-1_000, get(id).amount)
    }

    @Test
    fun anAmountOfZeroIsRejectedAndNothingChanges() = runBlocking<Unit> {
        val id = insert(amount = -5_000)

        assertFailsWith<IllegalArgumentException> { saveAmount(id, 0) }

        assertEquals(-5_000, get(id).amount)
    }

    // --- rule 1: reconciled rows ---

    @Test
    fun aReconciledRowWhoseAmountChangesBecomesClearedButNotReconciled() = runBlocking<Unit> {
        val id = insert(cleared = true, reconciled = true)

        saveAmount(id, -9_999)

        val row = get(id)
        assertEquals(-9_999, row.amount)
        assertTrue(row.isCleared)
        assertFalse(row.isReconciled)
    }

    @Test
    fun aReconciledRowEditedWithoutChangingItsAmountStaysReconciled() = runBlocking<Unit> {
        val id = insert(cleared = true, reconciled = true)

        transactions.saveTransactionEdit(get(id).copy(memo = "new memo"), emptyList(), null)

        assertTrue(get(id).isReconciled)
        assertEquals("new memo", get(id).memo)
    }

    @Test
    fun theReconcileRuleAppliesThroughUpdateTransactionToo() = runBlocking<Unit> {
        val id = insert(cleared = true, reconciled = true)

        transactions.updateTransaction(get(id).copy(amount = -1_234))

        assertEquals(-1_234, get(id).amount)
        assertTrue(get(id).isCleared)
        assertFalse(get(id).isReconciled)
    }

    // --- rule 2: transfers ---

    @Test
    fun aTransfersOtherSideMovesToTheMatchingOppositeAmount() = runBlocking<Unit> {
        val (out, inn) = transfer()

        saveAmount(out, -62_500)

        assertEquals(-62_500, get(out).amount)
        val other = get(inn)
        assertEquals(62_500, other.amount)
        assertEquals(inn, other.id)
        assertEquals(out, other.transferId)
        assertEquals(inn, get(out).transferId)
    }

    @Test
    fun editingTheIncomingSideMirrorsTheOutgoingSide() = runBlocking<Unit> {
        val (out, inn) = transfer()

        saveAmount(inn, 10_000)

        assertEquals(-10_000, get(out).amount)
        assertEquals(10_000, get(inn).amount)
    }

    @Test
    fun aReconciledOtherSideBecomesClearedButNotReconciled() = runBlocking<Unit> {
        val (out, inn) = transfer(inReconciled = true)

        saveAmount(out, -40_000)

        val other = get(inn)
        assertEquals(40_000, other.amount)
        assertTrue(other.isCleared)
        assertFalse(other.isReconciled)
        assertFalse(get(out).isCleared) // the edited side was never cleared and stays that way
    }

    @Test
    fun bothReconciledSidesDropToClearedTogether() = runBlocking<Unit> {
        val (out, inn) = transfer(outReconciled = true, inReconciled = true)

        saveAmount(out, -40_000)

        listOf(out, inn).forEach { id ->
            assertTrue(get(id).isCleared)
            assertFalse(get(id).isReconciled)
        }
    }

    @Test
    fun aReconciledOtherSideIsLeftAloneWhenTheAmountIsUnchanged() = runBlocking<Unit> {
        val (out, inn) = transfer(inReconciled = true)

        transactions.saveTransactionEdit(get(out).copy(memo = "rent"), emptyList(), null)

        assertTrue(get(inn).isReconciled)
        assertEquals(50_000, get(inn).amount)
    }

    @Test
    fun aSplitOtherSideBlocksTheChangeAndNothingIsSaved() = runBlocking<Unit> {
        val (out, inn) = transfer()
        transactions.saveTransactionEdit(get(inn), emptyList(), listOf(
            SplitItem(transactionId = inn, categoryId = null, amount = 30_000),
            SplitItem(transactionId = inn, categoryId = null, amount = 20_000)
        ))

        val error = assertFailsWith<IllegalArgumentException> { saveAmount(out, -60_000) }

        assertTrue(error.message!!.contains("split"), error.message)
        assertEquals(-50_000, get(out).amount)
        assertEquals(50_000, get(inn).amount)
    }

    @Test
    fun anOtherSideThatIsAnInvestmentTradeBlocksTheChange() = runBlocking<Unit> {
        val sell = insert(amount = 50_000, account = savings, type = "SELL")
        val out = insert(amount = -50_000)
        transactions.updateTransaction(get(out).copy(transferId = sell))
        transactions.updateTransaction(get(sell).copy(transferId = out))

        assertFailsWith<IllegalArgumentException> { saveAmount(out, -45_000) }

        assertEquals(-50_000, get(out).amount)
        assertEquals(50_000, get(sell).amount)
    }

    // --- rule 3: splits ---

    @Test
    fun aSplitRowCannotChangeItsAmountWithoutNewLinesThatAddUp() = runBlocking<Unit> {
        val id = insert(amount = -1_000)
        transactions.saveTransactionEdit(get(id), emptyList(), listOf(
            SplitItem(transactionId = id, categoryId = null, amount = -600),
            SplitItem(transactionId = id, categoryId = null, amount = -400)
        ))

        assertFailsWith<IllegalArgumentException> { saveAmount(id, -1_500, splits = null) }

        assertEquals(-1_000, get(id).amount)
        assertEquals(listOf(-600L, -400L), splits(id).map { it.amount })
    }

    @Test
    fun aSplitRowSavesItsNewAmountWithLinesThatAddUp() = runBlocking<Unit> {
        val id = insert(amount = -1_000)
        transactions.saveTransactionEdit(get(id), emptyList(), listOf(
            SplitItem(transactionId = id, categoryId = null, amount = -600),
            SplitItem(transactionId = id, categoryId = null, amount = -400)
        ))

        saveAmount(id, -1_500, splits = listOf(
            SplitItem(transactionId = id, categoryId = null, amount = -600),
            SplitItem(transactionId = id, categoryId = null, amount = -900)
        ))

        assertEquals(-1_500, get(id).amount)
        assertEquals(listOf(-600L, -900L), splits(id).map { it.amount })
    }

    @Test
    fun linesThatDontAddUpToTheNewAmountSaveNothing() = runBlocking<Unit> {
        val id = insert(amount = -1_000, cleared = true, reconciled = true)
        transactions.saveTransactionEdit(get(id), emptyList(), listOf(
            SplitItem(transactionId = id, categoryId = null, amount = -600),
            SplitItem(transactionId = id, categoryId = null, amount = -400)
        ))

        assertFailsWith<IllegalArgumentException> {
            saveAmount(id, -1_500, splits = listOf(
                SplitItem(transactionId = id, categoryId = null, amount = -600),
                SplitItem(transactionId = id, categoryId = null, amount = -400)
            ))
        }

        assertEquals(-1_000, get(id).amount)
        assertTrue(get(id).isReconciled)
        assertEquals(listOf(-600L, -400L), splits(id).map { it.amount })
    }

    // --- investment cash rows stay locked ---

    @Test
    fun theCashSideOfAnInvestmentTradeCantChangeItsAmount() = runBlocking<Unit> {
        for (type in listOf("BUY", "SELL", "SPLIT", "RETOFCAP", "SHRSIN", "SHRSOUT", "JOURNAL")) {
            val id = insert(amount = -2_000, type = type)

            val error = assertFailsWith<IllegalArgumentException>(type) { saveAmount(id, -2_500) }

            assertTrue(error.message!!.contains("investment", ignoreCase = true), error.message)
            assertEquals(-2_000, get(id).amount, type)
        }
    }

    @Test
    fun theCashSideOfAnInvestmentTradeCanStillHaveItsMemoEdited() = runBlocking<Unit> {
        val id = insert(amount = -2_000, type = "BUY")

        transactions.saveTransactionEdit(get(id).copy(memo = "note"), emptyList(), null)

        assertEquals("note", get(id).memo)
    }

    @Test
    fun aDepositLinkedToARecordedSaleIsLocked() = runBlocking<Unit> {
        val id = insert(amount = 3_000, type = null)
        transaction(database) {
            LotSales.insert {
                it[accountId] = checking.toInt()
                it[symbol] = "VTI"
                it[acquiredDate] = 0L
                it[saleDate] = 0L
                it[shares] = 1.0
                it[costBasis] = 2_000L
                it[proceeds] = 3_000L
                it[cashTransactionId] = id.toInt()
            }
        }

        assertFailsWith<IllegalArgumentException> { saveAmount(id, 3_500) }

        assertEquals(3_000, get(id).amount)
        assertNotNull(transactions.getAmountEditContext(id).lockedReason)
    }

    @Test
    fun aReinvestedDividendIsLockedButAPlainDividendIsNot() = runBlocking<Unit> {
        val reinvested = insert(amount = 1_000, type = "INCOME", importId = "DIV-1")
        insert(amount = -1_000, type = "BUY", importId = "DIV-1:reinvest-buy")
        val plain = insert(amount = 2_000, type = "INCOME", importId = "DIV-2")

        assertFailsWith<IllegalArgumentException> { saveAmount(reinvested, 1_100) }
        saveAmount(plain, 2_100)

        assertEquals(1_000, get(reinvested).amount)
        assertEquals(2_100, get(plain).amount)
    }

    // --- what the edit dialog is told ---

    @Test
    fun theEditContextOfAPlainRowHasNoLockAndNoTransfer() = runBlocking<Unit> {
        val context = transactions.getAmountEditContext(insert())

        assertNull(context.lockedReason)
        assertNull(context.transferAccountName)
        assertFalse(context.transferReconciled)
    }

    @Test
    fun theEditContextNamesTheTransfersOtherAccountAndWhetherItIsReconciled() = runBlocking<Unit> {
        val (out, inn) = transfer(inReconciled = true)

        val context = transactions.getAmountEditContext(out)
        assertEquals("Savings", context.transferAccountName)
        assertTrue(context.transferReconciled)
        assertNull(context.lockedReason)

        val back = transactions.getAmountEditContext(inn)
        assertEquals("Checking", back.transferAccountName)
        assertFalse(back.transferReconciled)
    }

    @Test
    fun theEditContextOfATradeExplainsTheLock() = runBlocking<Unit> {
        val context = transactions.getAmountEditContext(insert(type = "BUY"))

        assertNotNull(context.lockedReason)
    }

    @Test
    fun theEditContextLocksATransferWhoseOtherSideIsSplit() = runBlocking<Unit> {
        val (out, inn) = transfer()
        transactions.saveTransactionEdit(get(inn), emptyList(), listOf(
            SplitItem(transactionId = inn, categoryId = null, amount = 30_000),
            SplitItem(transactionId = inn, categoryId = null, amount = 20_000)
        ))

        assertNotNull(transactions.getAmountEditContext(out).lockedReason)
    }
}
