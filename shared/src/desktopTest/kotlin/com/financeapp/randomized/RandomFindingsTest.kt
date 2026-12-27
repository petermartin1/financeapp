package com.financeapp.randomized

import com.financeapp.data.fileimport.ImportSummary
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
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The problems found while writing the random sequences (TODO 7.6), each as the shortest way to see it. They fail
 * today, so they are skipped: remove the @Ignore (and the matching [KnownIssue]) when fixing one.
 */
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

    @Ignore("open: TODO 7.7")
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

    @Ignore("open: TODO 7.7")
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

    @Ignore("open: TODO 7.9")
    @Test
    fun `importing a brokerage file again does not apply a sale it refused`() = runBlocking<Unit> {
        val broker = account("Broker")
        val file = arrayOf(
            row("T1", 2, InvestmentAction.BUY, 10.0, 1_000), row("T2", 5, InvestmentAction.SELL, 15.0, 900),
            row("T3", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)
        )
        assertEquals(1, import(broker, *file).getOrThrow().notApplied.size)
        assertEquals(20.0, shares(broker))

        import(broker, *file).getOrThrow()

        assertEquals(20.0, shares(broker))
    }

    @Ignore("open: TODO 7.10")
    @Test
    fun `undoing a sale entered before an earlier split gives back split shares`() = runBlocking<Unit> {
        val broker = account("Broker")
        import(broker, row("T1", 2, InvestmentAction.BUY, 10.0, 1_000)).getOrThrow()
        val holding = stack.investmentRepository.getHoldingsByAccount(broker).first().single()
        val sale = stack.investmentRepository.sellShares(holding.id, 4.0, 500, LocalDate(2026, 3, 20).toStoredMillis()).single()
        import(broker, row("T2", 9, InvestmentAction.SPLIT, 0.0, 0, ratio = 2.0)).getOrThrow()

        // Refusing would do too; giving back the wrong number of shares would not.
        try { stack.investmentRepository.undoSale(sale.id) } catch (_: IllegalArgumentException) { return@runBlocking }

        assertEquals(20.0, shares(broker))
    }

    @Ignore("open: TODO 7.8")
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
}
