package com.financeapp.data.repository

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.DividendEvents
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Applying imported brokerage activity to an investment account (TODO 3.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class InvestmentImportTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private var cashChanges = 0
    private var account = 0L

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher(), onCashChanged = { cashChanges++ })
        account = database.insertAccountRow()
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private fun row(
        fitId: String, action: InvestmentAction, amount: Long, date: LocalDate = LocalDate(2024, 1, 5),
        symbol: String? = "AAPL", shares: Double = 0.0, incomeType: String? = null, memo: String? = null
    ) = ImportedInvestmentTransaction(fitId, date, action, symbol, "Apple Inc.".takeIf { symbol == "AAPL" }, shares, amount, incomeType, memo)

    private data class Cash(val amount: Long, val memo: String?, val type: String?, val importId: String?, val categoryId: Long?)

    private fun cashRows() = transaction(database) {
        Transactions.selectAll().orderBy(Transactions.id).map {
            Cash(it[Transactions.amount], it[Transactions.memo], it[Transactions.transactionType], it[Transactions.importId],
                it[Transactions.categoryId]?.value?.toLong())
        }
    }

    private fun incomeCategory(name: String) = transaction(database) {
        Categories.insertAndGetId { it[Categories.name] = name; it[Categories.type] = "INCOME" }.value.toLong()
    }

    @Test
    fun `a buy adds a lot and debits the cash, a sale draws it down and credits the proceeds`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1501_00L, shares = 10.0),
            row("S1", InvestmentAction.SELL, 999_00L, date = LocalDate(2024, 2, 10), shares = 4.0)
        ))

        assertEquals(2, result.imported)
        assertEquals(0, result.duplicates)
        assertEquals(emptyList(), result.notApplied)
        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals("AAPL", holding.symbol)
        assertEquals("Apple Inc.", holding.name)
        assertEquals(6.0, holding.shares, 1e-9)
        assertEquals(1501_00L - 600_40L, holding.costBasis)
        val sale = repository.getSales(holding.id).first().single()
        assertEquals(LocalDate(2024, 1, 5).toStoredMillis(), sale.acquiredDate)
        assertEquals(LocalDate(2024, 2, 10).toStoredMillis(), sale.saleDate)
        assertEquals(600_40L, sale.costBasis)
        assertEquals(999_00L, sale.proceeds)
        assertEquals(
            listOf(Cash(-1501_00L, "Buy AAPL", "BUY", "B1", null), Cash(999_00L, "Sell AAPL", "SELL", "S1", null)),
            cashRows().map { it.copy(categoryId = null) }
        )
        assertTrue(cashChanges > 0)
    }

    @Test
    fun `importing the same statement twice changes nothing the second time`() = runTest {
        val rows = listOf(row("B1", InvestmentAction.BUY, 100_00L, shares = 1.0), row("C1", InvestmentAction.CASH, 500_00L, symbol = null, memo = "Deposit"))
        repository.importInvestmentTransactions(account, rows)

        val again = repository.importInvestmentTransactions(account, rows)

        assertEquals(0, again.imported)
        assertEquals(2, again.duplicates)
        assertEquals(1.0, repository.getHoldingsByAccount(account).first().single().shares)
        assertEquals(2, cashRows().size)
    }

    @Test
    fun `a sale of more shares than were held is reported and leaves the rest imported`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 100_00L, shares = 1.0),
            row("S1", InvestmentAction.SELL, 500_00L, date = LocalDate(2024, 2, 1), shares = 5.0)
        ))

        assertEquals(1, result.imported)
        assertEquals(1, result.notApplied.size)
        assertTrue("AAPL" in result.notApplied.single(), result.notApplied.single())
        assertEquals(1.0, repository.getHoldingsByAccount(account).first().single().shares)
        assertEquals(listOf("B1"), cashRows().map { it.importId })

        // Once the missing purchase is entered, importing the statement again applies the sale.
        repository.importInvestmentTransactions(account, listOf(row("B0", InvestmentAction.BUY, 400_00L, date = LocalDate(2023, 1, 1), shares = 4.0)))
        val retry = repository.importInvestmentTransactions(account, listOf(
            row("S1", InvestmentAction.SELL, 500_00L, date = LocalDate(2024, 2, 1), shares = 5.0)
        ))
        assertEquals(1, retry.imported)
        assertEquals(0.0, repository.getHoldingsByAccount(account).first().single().shares, 1e-9)
    }

    @Test
    fun `a sale on the same day as the buy in the file is applied after it`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("S1", InvestmentAction.SELL, 120_00L, shares = 1.0),
            row("B1", InvestmentAction.BUY, 100_00L, shares = 1.0)
        ))

        assertEquals(2, result.imported)
        assertEquals(emptyList(), result.notApplied)
    }

    @Test
    fun `a dividend credits the cash as dividend income and is listed on the holding`() = runTest {
        val dividends = incomeCategory("Dividend Income")
        val interest = incomeCategory("Interest Income")
        repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, shares = 10.0),
            row("I1", InvestmentAction.INCOME, 12_34L, date = LocalDate(2024, 3, 15), incomeType = "DIV"),
            row("I2", InvestmentAction.INCOME, 56L, date = LocalDate(2024, 3, 31), symbol = null, incomeType = "INTEREST")
        ))

        val (_, div, int) = cashRows()
        assertEquals(Cash(12_34L, "Dividend AAPL", "INCOME", "I1", dividends), div)
        assertEquals(Cash(56L, "Interest", "INCOME", "I2", interest), int)
        val event = transaction(database) { DividendEvents.selectAll().single() }
        assertEquals(12_34L, event[DividendEvents.amount])
        assertEquals(10.0, event[DividendEvents.shares])
        assertEquals(1_23L, event[DividendEvents.perShare])
    }

    @Test
    fun `a reinvested dividend is income that buys shares, leaving the cash unchanged`() = runTest {
        val dividends = incomeCategory("Dividend Income")
        repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, shares = 10.0),
            row("R1", InvestmentAction.REINVEST, 50_00L, date = LocalDate(2024, 3, 20), shares = 0.2, incomeType = "DIV")
        ))

        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals(10.2, holding.shares, 1e-9)
        assertEquals(1050_00L, holding.costBasis)
        val reinvestRows = cashRows().drop(1)
        assertEquals(listOf(50_00L, -50_00L), reinvestRows.map { it.amount })
        assertEquals(dividends, reinvestRows.first().categoryId)
        assertEquals(0L, reinvestRows.sumOf { it.amount })
        assertTrue(transaction(database) { DividendEvents.selectAll().single()[DividendEvents.isReinvested] })

        // Its two cash rows still dedupe as one row of the file.
        val again = repository.importInvestmentTransactions(account, listOf(
            row("R1", InvestmentAction.REINVEST, 50_00L, date = LocalDate(2024, 3, 20), shares = 0.2, incomeType = "DIV")
        ))
        assertEquals(1, again.duplicates)
    }

    @Test
    fun `a cash row is stored as it is`() = runTest {
        repository.importInvestmentTransactions(account, listOf(row("C1", InvestmentAction.CASH, -25_00L, symbol = null, memo = "Wire fee")))

        assertEquals(listOf(Cash(-25_00L, "Wire fee", "CASH", "C1", null)), cashRows())
        assertEquals(emptyList(), repository.getHoldingsByAccount(account).first())
    }

    @Test
    fun `a buy into an existing holding adds a lot to it`() = runTest {
        val holdingId = repository.addHoldingPurchase(account, "aapl", null, 2.0, 200_00L, LocalDate(2023, 1, 1).toStoredMillis(), null, null)

        repository.importInvestmentTransactions(account, listOf(row("B1", InvestmentAction.BUY, 100_00L, shares = 1.0)))

        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals(holdingId, holding.id)
        assertEquals(3.0, holding.shares)
        assertEquals(2, repository.getLots(holdingId).first().size)
    }
}
