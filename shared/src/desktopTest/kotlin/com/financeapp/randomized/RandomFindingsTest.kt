package com.financeapp.randomized

import com.financeapp.data.fileimport.ImportSummary
import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.db.schema.AppliedShareEvents
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The problems found while writing the random sequences (TODO 7.6), each as the shortest way to see it. */
class RandomFindingsTest {
    private val db = createTestDatabase()
    private val stack = ImportTestStack(db, Dispatchers.Unconfined)

    private fun account(name: String) = runBlocking { stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = name)) }

    private fun row(id: String, day: Int, action: InvestmentAction, shares: Double, cents: Long, ratio: Double? = null) =
        ImportedInvestmentTransaction(id, LocalDate(2026, 3, day), action, "AAA", null, shares, cents, incomeType = "DIV", splitRatio = ratio)

    private suspend fun import(account: Long, vararg rows: ImportedInvestmentTransaction): Result<ImportSummary> =
        stack.importRepository.importInvestmentTransactions(rows.toList(), account)

    private suspend fun shares(account: Long) = stack.investmentRepository.getHoldingsByAccount(account).first().sumOf { it.shares }

    private suspend fun deleteRow(importId: String) =
        stack.transactionRepository.deleteTransaction(db.ledgerSnapshot().txns.values.single { it.importId == importId }.id)

    @Test
    fun `a brokerage file still imports after a reinvested dividend's income row was deleted`() = runBlocking<Unit> {
        val broker = account("Broker")
        val dividend = row("T1", 5, InvestmentAction.REINVEST, 2.0, 500)
        import(broker, dividend).getOrThrow()
        deleteRow("T1")

        val next = import(broker, dividend, row("T2", 9, InvestmentAction.BUY, 10.0, 1_000))

        assertEquals(null, next.exceptionOrNull()?.message)
        assertEquals(12.0, shares(broker))
    }

    @Test
    fun `a bank file still imports after the first part of a split with a transfer was deleted`() = runBlocking<Unit> {
        val checking = account("Checking")
        account("Savings")
        val line = "D3/14/2026\nT-50.00\nPLandlord\nSFood\n$-20.00\nS[Savings]\n$-30.00\n^\n"
        stack.importRepository.importQifFile("!Type:Bank\n$line", checking).getOrThrow()
        stack.transactionRepository.deleteTransaction(db.ledgerSnapshot().txns.values.single { it.amount == -2_000L }.id)

        val next = stack.importRepository.importQifFile("!Type:Bank\n${line}D3/20/2026\nT-7.00\nPCafe\n^\n", checking)

        assertEquals(null, next.exceptionOrNull()?.message)
    }

    @Test
    fun `importing a brokerage file again does not apply a sale it refused`() = runBlocking<Unit> {
        val broker = account("Broker")
        val file = arrayOf(
            row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 5, InvestmentAction.SELL, 15.0, 900),
            row("T3", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)
        )
        assertEquals(1, import(broker, *file).getOrThrow().notApplied.size)
        assertEquals(20.0, shares(broker))

        val again = import(broker, *file).getOrThrow()

        assertEquals(20.0, shares(broker))
        assertTrue("30 shares" in again.notApplied.single(), again.notApplied.single())
    }

    /** A split recorded after a later-dated sale, as versions before 7.16 was fixed allowed. */
    private fun lateSplit(broker: Long, on: LocalDate) = transaction(db) {
        AppliedShareEvents.insert {
            it[accountId] = broker.toInt(); it[symbol] = "AAA"; it[kind] = "SPLIT"; it[ratio] = 2.0
            it[date] = on.toStoredMillis(); it[recordedAt] = System.currentTimeMillis(); it[transactionId] = 0
        }
    }

    @Test
    fun `a sale entered before an earlier-dated split was imported is not undone`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()
        val holding = stack.investmentRepository.getHoldingsByAccount(broker).first().single()
        val sale = stack.investmentRepository.sellShares(holding.id, 4.0, 500, LocalDate(2026, 3, 20).toStoredMillis()).single()
        Thread.sleep(5) // imported later than the sale was entered
        lateSplit(broker, LocalDate(2026, 3, 9))

        val refused = assertFailsWith<IllegalArgumentException> { stack.investmentRepository.undoSale(sale.id) }

        assertTrue("split" in refused.message.orEmpty(), refused.message)
        assertEquals(6.0, shares(broker))
    }

    @Test
    fun `dating the lot after the split does not make that sale undoable`() = runBlocking<Unit> {
        val broker = account("Broker")
        val investments = stack.investmentRepository
        val holding = investments.insertHolding(Holding(accountId = broker, symbol = "AAA", name = null, shares = 10.0, costBasis = 1_000))
        val sale = investments.sellShares(holding, 4.0, 500, LocalDate(2026, 3, 20).toStoredMillis()).single()
        Thread.sleep(5)
        lateSplit(broker, LocalDate(2026, 3, 9))
        val lot = investments.getLots(holding).first().single()
        investments.updateHoldingLot(lot.copy(acquiredDate = LocalDate(2026, 3, 12).toStoredMillis(), dateUnknown = false))

        assertFailsWith<IllegalArgumentException> { investments.undoSale(sale.id) }
    }

    @Test
    fun `a sale entered after the split can still be undone`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()
        Thread.sleep(5) // entered later than the split, as it would be by hand
        val holding = stack.investmentRepository.getHoldingsByAccount(broker).first().single()
        val sale = stack.investmentRepository.sellShares(holding.id, 4.0, 500, LocalDate(2026, 3, 20).toStoredMillis()).single()

        stack.investmentRepository.undoSale(sale.id)

        assertEquals(20.0, shares(broker))
    }

    @Test
    fun `importing again after deleting a buy's cash row does not add its shares twice`() = runBlocking<Unit> {
        val broker = account("Broker")
        val buy = row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)
        import(broker, buy).getOrThrow()
        deleteRow("T1")
        assertEquals(10.0, shares(broker))

        import(broker, buy).getOrThrow()

        assertEquals(10.0, shares(broker))
    }

    @Test
    fun `a deleted dividend and its reinvestment do not come back as extra shares`() = runBlocking<Unit> {
        val broker = account("Broker")
        val dividend = row("T1", 5, InvestmentAction.REINVEST, 2.0, 500)
        import(broker, dividend).getOrThrow()
        deleteRow("T1")
        deleteRow("T1:reinvest-buy")

        import(broker, dividend).getOrThrow()

        assertEquals(2.0, shares(broker))
    }

    @Test
    fun `a file rebuilds a holding that was deleted along with its cash rows`() = runBlocking<Unit> {
        val broker = account("Broker")
        val buy = row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)
        import(broker, buy).getOrThrow()
        deleteRow("T1")
        stack.investmentRepository.deleteHolding(stack.investmentRepository.getHoldingsByAccount(broker).first().single().id)

        import(broker, buy).getOrThrow()
        import(broker, buy).getOrThrow()

        assertEquals(10.0, shares(broker))
    }

    @Test
    fun `an undone sale can be imported again even if its deposit had been deleted`() = runBlocking<Unit> {
        val broker = account("Broker")
        val buy = row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)
        val sale = row("T2", 5, InvestmentAction.SELL, 4.0, 900)
        import(broker, buy, sale).getOrThrow()
        deleteRow("T2")
        import(broker, buy, sale).getOrThrow()
        assertEquals(6.0, shares(broker), "still sold once")
        stack.investmentRepository.undoSale(stack.investmentRepository.getAllSales().single().id)
        assertEquals(10.0, shares(broker))

        import(broker, buy, sale).getOrThrow()

        assertEquals(6.0, shares(broker))
    }

    @Test
    fun `an account with a deleted trade row can be deleted`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()
        deleteRow("T1")

        stack.accountRepository.deleteAccount(broker)

        assertEquals(null, stack.accountRepository.getAccountById(broker))
    }

    @Test
    fun `shares from before a recorded split are imported at their count after it`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()

        import(broker, row("T3", 4, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()
        assertEquals(40.0, shares(broker))
        import(broker, row("T4", 5, InvestmentAction.REINVEST, 1.0, 100), row("T5", 6, InvestmentAction.SHARES_IN, 3.0, 300)).getOrThrow()
        assertEquals(48.0, shares(broker))

        // On the split's own date and after, the file already counts split shares.
        import(broker, row("T6", 9, InvestmentAction.BUY, 5.0, 500), row("T7", 12, InvestmentAction.BUY, 5.0, 500)).getOrThrow()
        assertEquals(58.0, shares(broker))
        assertEquals(3_400L, stack.investmentRepository.getHoldingsByAccount(broker).first().single().costBasis)
    }

    @Test
    fun `shares from before several splits are converted through each later one`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(
            broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 5, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0),
            row("T3", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 1.5)
        ).getOrThrow()
        assertEquals(30.0, shares(broker))

        import(broker, row("T4", 3, InvestmentAction.BUY, 10.0, 1_000), row("T5", 7, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()

        assertEquals(30.0 + 30.0 + 15.0, shares(broker))
    }

    @Test
    fun `a bank line matching both a scheduled and a hand-entered loan payment imports once`() = runBlocking<Unit> {
        val checking = account("Checking")
        val loan = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN))
        val loans = LoanRepositoryImpl(db, Dispatchers.Unconfined)
        loans.recordPayment(loan, checking, LocalDate(2026, 3, 14), 10_000, 0, importId = "SCHEDULED_1")
        loans.recordPayment(loan, checking, LocalDate(2026, 3, 15), 10_000, 0)

        val result = stack.importRepository.importQifFile("!Type:Bank\nD3/14/2026\nT-100.00\nPTransfer\nL[Mortgage]\n^\n", checking)

        assertEquals(null, result.exceptionOrNull()?.message)
        assertEquals(-20_000L, stack.accountRepository.getAccountBalance(checking))
    }

    @Test
    fun `two bank lines pair one each with a scheduled and a hand-entered loan payment`() = runBlocking<Unit> {
        val checking = account("Checking")
        val loan = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN))
        val loans = LoanRepositoryImpl(db, Dispatchers.Unconfined)
        loans.recordPayment(loan, checking, LocalDate(2026, 3, 14), 10_000, 0, importId = "SCHEDULED_1")
        loans.recordPayment(loan, checking, LocalDate(2026, 3, 15), 10_000, 0)
        val file = "!Type:Bank\nD3/14/2026\nT-100.00\nPTransfer\nL[Mortgage]\n^\nD3/15/2026\nT-100.00\nPTransfer\nL[Mortgage]\n^\n"

        val first = stack.importRepository.importQifFile(file, checking)
        assertEquals(null, first.exceptionOrNull()?.message)
        assertEquals(-20_000L, stack.accountRepository.getAccountBalance(checking))

        assertEquals(2, stack.importRepository.importQifFile(file, checking).getOrThrow().duplicates)
        assertEquals(-20_000L, stack.accountRepository.getAccountBalance(checking))
    }

    private suspend fun edit(importId: String, change: (com.financeapp.domain.model.Transaction) -> com.financeapp.domain.model.Transaction) {
        val id = db.ledgerSnapshot().txns.values.single { it.importId == importId }.id
        stack.transactionRepository.updateTransaction(change(stack.transactionRepository.getTransactionById(id)!!))
    }

    private suspend fun undoOnlySale() = stack.investmentRepository.undoSale(stack.investmentRepository.getAllSales().single().id)

    @Test
    fun `deleting a split's row does not make the app forget the split`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(
            broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 4, InvestmentAction.SELL, 4.0, 500),
            row("T3", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)
        ).getOrThrow()
        deleteRow("T3")

        assertFailsWith<IllegalArgumentException> { undoOnlySale() }
        assertEquals(2.0, stack.investmentRepository.getAllSales().single().splitFactor)
        import(broker, row("T4", 3, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()
        assertEquals(12.0 + 20.0, shares(broker))
        assertEquals(1, import(broker, row("T5", 5, InvestmentAction.SELL, 1.0, 100)).getOrThrow().notApplied.size)
    }

    @Test
    fun `changing the date of a split's row does not move the split`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()
        edit("T2") { it.copy(date = LocalDate(2026, 3, 1), memo = "my note") }

        import(broker, row("T3", 4, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()

        assertEquals(40.0, shares(broker))
    }

    @Test
    fun `deleting a return of capital's row does not let an earlier sale be undone`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(
            broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 4, InvestmentAction.SELL, 4.0, 500),
            row("T3", 9, InvestmentAction.RETURN_OF_CAPITAL, 0.0, 60)
        ).getOrThrow()
        deleteRow("T3")

        assertFailsWith<IllegalArgumentException> { undoOnlySale() }
    }

    @Test
    fun `a holding and split that were both deleted can be built again from separate files`() = runBlocking<Unit> {
        val broker = account("Broker")
        val buy = row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)
        val split = row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)
        import(broker, buy, split).getOrThrow()
        stack.investmentRepository.deleteHolding(stack.investmentRepository.getHoldingsByAccount(broker).first().single().id)
        deleteRow("T1"); deleteRow("T2")

        import(broker, buy).getOrThrow()
        assertEquals(10.0, shares(broker))
        import(broker, buy, split).getOrThrow()
        assertEquals(20.0, shares(broker))
    }

    @Test
    fun `a refused return of capital stays refused when the file is imported again`() = runBlocking<Unit> {
        for (after in listOf(InvestmentAction.SELL, InvestmentAction.SHARES_OUT)) {
            val broker = account("Broker $after")
            val file = arrayOf(
                // Refused at first because of the lot with no cost, then because of the shares gone since.
                row("T1", 2, InvestmentAction.BUY, 10.0, 0), row("T2", 3, InvestmentAction.BUY, 10.0, 5_000),
                row("T3", 5, InvestmentAction.RETURN_OF_CAPITAL, 0.0, 100), row("T4", 9, after, 10.0, 900)
            )
            assertEquals(1, import(broker, *file).getOrThrow().notApplied.size)
            val before = db.ledgerSnapshot()

            val again = import(broker, *file).getOrThrow()

            assertEquals(0, again.imported, "$after")
            assertTrue("by hand" in again.notApplied.single(), again.notApplied.single())
            assertEquals(before, db.ledgerSnapshot())
        }
    }

    @Test
    fun `an account with a recorded split can be deleted`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()

        stack.accountRepository.deleteAccount(broker)

        assertTrue(db.ledgerSnapshot().txns.isEmpty())
    }

    @Test
    fun `a holding deleted along with its rows can be built again one statement at a time`() = runBlocking<Unit> {
        val broker = account("Broker")
        val january = row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)
        val february = row("T2", 9, InvestmentAction.BUY, 5.0, 500)
        import(broker, january, february).getOrThrow()
        stack.investmentRepository.deleteHolding(stack.investmentRepository.getHoldingsByAccount(broker).first().single().id)
        deleteRow("T1"); deleteRow("T2")

        import(broker, january).getOrThrow()
        import(broker, february).getOrThrow()

        assertEquals(15.0, shares(broker))
    }

    @Test
    fun `a split dated before a sale already recorded is not applied as if the sale were not there`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 12, InvestmentAction.SELL, 4.0, 500)).getOrThrow()

        val late = import(broker, row("T3", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()

        // The 4 shares sold on the 12th were post-split ones: 10 became 20, and 16 are left.
        assertTrue(shares(broker) == 16.0 || late.notApplied.size == 1, "holds ${shares(broker)} shares, and nothing was reported")
    }

    @Test
    fun `undoing the later sale lets the split in, and then the sale`() = runBlocking<Unit> {
        val broker = account("Broker")
        val buy = row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)
        val split = row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)
        val sameDaySale = row("T3", 9, InvestmentAction.SELL, 4.0, 500) // sold on the split's day: post-split shares
        import(broker, buy, sameDaySale).getOrThrow()
        val refused = import(broker, split).getOrThrow().notApplied.single()
        assertTrue("2026-03-09" in refused && "Undo" in refused, refused)
        assertEquals(6.0, shares(broker))

        undoOnlySale()
        assertEquals(2, import(broker, buy, split, sameDaySale).getOrThrow().imported)

        assertEquals(16.0, shares(broker))
    }

    @Test
    fun `a split dated before shares already moved out is refused`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 12, InvestmentAction.SHARES_OUT, 4.0, 0)).getOrThrow()

        val refused = import(broker, row("T3", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow().notApplied.single()

        assertTrue("moved out" in refused, refused)
        assertEquals(6.0, shares(broker))
    }

    @Test
    fun `a split is still applied when only another security or account was sold since`() = runBlocking<Unit> {
        val broker = account("Broker")
        val other = account("Other")
        import(other, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 12, InvestmentAction.SELL, 4.0, 500)).getOrThrow()
        import(
            broker, row("T3", 2, InvestmentAction.BUY, 10.0, 1_000), row("T4", 4, InvestmentAction.SELL, 1.0, 100),
            row("T5", 2, InvestmentAction.BUY, 5.0, 500).copy(symbol = "BBB"), row("T6", 12, InvestmentAction.SELL, 5.0, 500).copy(symbol = "BBB")
        ).getOrThrow()

        import(broker, row("T7", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()

        assertEquals(18.0, shares(broker))
    }
}
