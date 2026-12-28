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

    private fun clearedIds() = transaction(database) {
        Transactions.selectAll().filter { it[Transactions.isCleared] }.map { it[Transactions.importId] }.toSet()
    }

    @Test
    fun `imported brokerage rows are cleared unless the file says otherwise`() = runTest { // TODO 5.9
        repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 100_00L, shares = 10.0),
            row("R1", InvestmentAction.REINVEST, 5_00L, date = LocalDate(2024, 2, 1), shares = 1.0, incomeType = "DIV"),
            row("B2", InvestmentAction.BUY, 100_00L, date = LocalDate(2024, 2, 2), shares = 1.0).copy(isCleared = false)
        ))
        repository.addHoldingPurchase(account, "MSFT", null, 1.0, 100L, LocalDate(2024, 2, 3).toStoredMillis(), null, null, paidFromCash = true)

        assertEquals(setOf<String?>("B1", "R1", "R1:reinvest-buy"), clearedIds())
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

    // --- Splits, return of capital and transfers in kind (TODO 3.7) ---

    private fun lots() = kotlinx.coroutines.runBlocking {
        repository.getLots(repository.getHoldingsByAccount(account).first().single().id).first()
            .map { Triple(it.shares, it.costBasis, it.acquiredDate) }
    }

    private fun split(fitId: String, ratio: Double, date: LocalDate, newUnits: Double = 0.0, cashInLieu: Long = 0L) =
        row(fitId, InvestmentAction.SPLIT, cashInLieu, date = date, shares = newUnits).copy(splitRatio = ratio)

    @Test
    fun `a split multiplies the shares of each lot held before it and keeps their cost`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 1, 5), shares = 10.0),
            row("B2", InvestmentAction.BUY, 600_00L, date = LocalDate(2023, 6, 5), shares = 3.0),
            split("SP1", 2.0, LocalDate(2024, 3, 1)),
            // Bought on the split date itself: already post-split shares.
            row("B3", InvestmentAction.BUY, 100_00L, date = LocalDate(2024, 3, 1), shares = 1.0)
        ))

        assertEquals(4, result.imported)
        assertEquals(emptyList(), result.notApplied)
        assertEquals(
            listOf(
                Triple(20.0, 1000_00L, LocalDate(2023, 1, 5).toStoredMillis()),
                Triple(6.0, 600_00L, LocalDate(2023, 6, 5).toStoredMillis()),
                Triple(1.0, 100_00L, LocalDate(2024, 3, 1).toStoredMillis())
            ),
            lots()
        )
        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals(27.0, holding.shares, 1e-9)
        assertEquals(1700_00L, holding.costBasis)
        // The split is listed in the register with no cash effect, which is also how a re-import knows it.
        val splitRow = cashRows().single { it.importId == "SP1" }
        assertEquals(0L, splitRow.amount)
        assertEquals("SPLIT", splitRow.type)
        assertEquals("Split AAPL 2-for-1", splitRow.memo)

        val again = repository.importInvestmentTransactions(account, listOf(split("SP1", 2.0, LocalDate(2024, 3, 1))))
        assertEquals(0, again.imported)
        assertEquals(1, again.duplicates)
        assertEquals(27.0, repository.getHoldingsByAccount(account).first().single().shares, 1e-9)
    }

    @Test
    fun `a reverse split divides the shares`() = runTest {
        repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 1, 5), shares = 30.0),
            split("SP1", 1.0 / 3.0, LocalDate(2024, 3, 1))
        ))

        assertEquals(10.0, lots().single().first, 1e-9)
        assertEquals("Split AAPL 1-for-3", cashRows().single { it.importId == "SP1" }.memo)
    }

    @Test
    fun `a split of a security not held is reported and writes nothing until the shares are entered`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(split("SP1", 2.0, LocalDate(2024, 3, 1))))

        assertEquals(0, result.imported)
        assertTrue("AAPL" in result.notApplied.single(), result.notApplied.single())
        assertEquals(emptyList(), cashRows())

        repository.importInvestmentTransactions(account, listOf(row("B1", InvestmentAction.BUY, 100_00L, date = LocalDate(2024, 1, 1), shares = 5.0)))
        val retry = repository.importInvestmentTransactions(account, listOf(split("SP1", 2.0, LocalDate(2024, 3, 1))))
        assertEquals(1, retry.imported)
        assertEquals(10.0, lots().single().first, 1e-9)
    }

    @Test
    fun `cash in lieu of a fractional share is a sale of that fraction`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 300_00L, date = LocalDate(2023, 1, 5), shares = 3.0),
            // 3-for-2 turns 3 shares into 4.5; the broker pays 12.34 for the half share and leaves 4.
            split("SP1", 1.5, LocalDate(2024, 3, 1), newUnits = 4.0, cashInLieu = 12_34L)
        ))

        assertEquals(emptyList(), result.notApplied)
        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals(4.0, holding.shares, 1e-9)
        assertEquals(266_67L, holding.costBasis)
        val sale = repository.getSales(holding.id).first().single()
        assertEquals(0.5, sale.shares, 1e-9)
        assertEquals(33_33L, sale.costBasis)
        assertEquals(12_34L, sale.proceeds)
        assertEquals(LocalDate(2023, 1, 5).toStoredMillis(), sale.acquiredDate)
        assertEquals(0L, cashRows().single { it.importId == "SP1" }.amount)
        val cash = cashRows().single { it.importId == "SP1:cash-in-lieu" }
        assertEquals(12_34L, cash.amount)
        assertEquals("Cash in lieu AAPL", cash.memo)
        assertEquals(cash.amount, sale.proceeds)

        // Undoing that fractional sale removes its deposit but leaves the split applied (and imported).
        repository.undoSale(sale.id)
        assertEquals(4.5, repository.getHoldingsByAccount(account).first().single().shares, 1e-9)
        assertEquals(listOf("B1", "SP1"), cashRows().map { it.importId })
        val again = repository.importInvestmentTransactions(account, listOf(split("SP1", 1.5, LocalDate(2024, 3, 1), newUnits = 4.0, cashInLieu = 12_34L)))
        assertEquals(1, again.duplicates)
        assertEquals(4.5, repository.getHoldingsByAccount(account).first().single().shares, 1e-9)
    }

    @Test
    fun `cash in lieu that does not match the shares held is reported, not guessed`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 300_00L, date = LocalDate(2023, 1, 5), shares = 3.0),
            // The file says 2 shares remain, but 3-for-2 of 3 shares is 4.5: not a fraction of one share.
            split("SP1", 1.5, LocalDate(2024, 3, 1), newUnits = 2.0, cashInLieu = 12_34L)
        ))

        assertEquals(1, result.notApplied.size)
        assertEquals(3.0, lots().single().first, 1e-9)
        assertEquals(listOf("B1"), cashRows().map { it.importId })
    }

    @Test
    fun `a return of capital lowers each lot's cost by its shares and credits the cash`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 1, 5), shares = 10.0),
            row("B2", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 6, 5), shares = 5.0),
            row("RC1", InvestmentAction.RETURN_OF_CAPITAL, 30_00L, date = LocalDate(2024, 3, 15))
        ))

        assertEquals(emptyList(), result.notApplied)
        assertEquals(listOf(980_00L, 990_00L), lots().map { it.second })
        assertEquals(1970_00L, repository.getHoldingsByAccount(account).first().single().costBasis)
        val credit = cashRows().single { it.importId == "RC1" }
        assertEquals(Cash(30_00L, "Return of capital AAPL", "RETOFCAP", "RC1", null), credit.copy(categoryId = null))
        assertTrue(credit.categoryId != null, "filed as a transfer, not as income")
    }

    @Test
    fun `a return of capital split unevenly across lots still adds up to the cent`() = runTest {
        repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 100_00L, date = LocalDate(2023, 1, 5), shares = 1.0),
            row("B2", InvestmentAction.BUY, 100_00L, date = LocalDate(2023, 2, 5), shares = 1.0),
            row("B3", InvestmentAction.BUY, 100_00L, date = LocalDate(2023, 3, 5), shares = 1.0),
            row("RC1", InvestmentAction.RETURN_OF_CAPITAL, 10_00L, date = LocalDate(2024, 3, 15))
        ))

        val costs = lots().map { it.second }
        assertEquals(300_00L - 10_00L, costs.sum())
        assertTrue(costs.all { it in 96_66L..96_67L }, costs.toString())
    }

    @Test
    fun `a return of capital larger than a lot's cost takes the cost to zero and credits all the cash`() = runTest { // the rest is a gain: ReturnOfCapitalGainTest
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 10_00L, date = LocalDate(2023, 1, 5), shares = 10.0),
            row("RC1", InvestmentAction.RETURN_OF_CAPITAL, 20_00L, date = LocalDate(2024, 3, 15))
        ))

        assertEquals(emptyList(), result.notApplied)
        assertEquals(0L, lots().single().second)
        assertEquals(listOf("B1", "RC1"), cashRows().map { it.importId })
        assertEquals(20_00L, cashRows().last().amount)
    }

    @Test
    fun `shares transferred in add a lot at their cost basis and original purchase date, with no cash`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("T1", InvestmentAction.SHARES_IN, 286_00L, date = LocalDate(2024, 1, 10), shares = 3.0)
                .copy(acquiredDate = LocalDate(2020, 1, 15))
        ))

        assertEquals(1, result.imported)
        assertEquals(listOf(Triple(3.0, 286_00L, LocalDate(2020, 1, 15).toStoredMillis())), lots())
        assertEquals(listOf(Cash(0L, "Shares in AAPL", "SHRSIN", "T1", null)), cashRows().map { it.copy(categoryId = null) })
        assertEquals(emptyList(), transaction(database) { com.financeapp.db.schema.LotSales.selectAll().toList() })
    }

    @Test
    fun `shares transferred out leave the oldest lots first, with their cost, and are not a sale`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 1, 5), shares = 10.0),
            row("B2", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 6, 5), shares = 5.0),
            row("T1", InvestmentAction.SHARES_OUT, 0L, date = LocalDate(2024, 1, 10), shares = 12.0)
        ))

        assertEquals(emptyList(), result.notApplied)
        assertEquals(listOf(Triple(3.0, 600_00L, LocalDate(2023, 6, 5).toStoredMillis())), lots())
        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals(emptyList(), repository.getSales(holding.id).first())
        assertEquals(Cash(0L, "Shares out AAPL", "SHRSOUT", "T1", null), cashRows().single { it.importId == "T1" }.copy(categoryId = null))
    }

    @Test
    fun `transferring out more shares than were held is reported, not applied`() = runTest {
        val result = repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 1, 5), shares = 10.0),
            row("T1", InvestmentAction.SHARES_OUT, 0L, date = LocalDate(2024, 1, 10), shares = 11.0)
        ))

        assertEquals(1, result.notApplied.size)
        assertEquals(10.0, lots().single().first)
        assertEquals(listOf("B1"), cashRows().map { it.importId })
    }

    @Test
    fun `a sale made before a later split or return of capital can't be undone, since its shares and cost have changed`() = runTest {
        repository.importInvestmentTransactions(account, listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2023, 1, 5), shares = 10.0),
            row("S1", InvestmentAction.SELL, 500_00L, date = LocalDate(2024, 2, 1), shares = 4.0),
            split("SP1", 2.0, LocalDate(2024, 3, 1))
        ))
        val holding = repository.getHoldingsByAccount(account).first().single()
        val sale = repository.getSales(holding.id).first().single()

        val error = kotlin.runCatching { repository.undoSale(sale.id) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException && "split" in error.message.orEmpty(), error.toString())
        assertEquals(12.0, repository.getHoldingsByAccount(account).first().single().shares, 1e-9)
        assertEquals(1, repository.getSales(holding.id).first().size)
    }

    @Test
    fun `a journal between sub-accounts lists a row with no amount and leaves the shares and cash as they were`() = runTest {
        val rows = listOf(
            row("B1", InvestmentAction.BUY, 1000_00L, date = LocalDate(2024, 1, 5), shares = 10.0),
            row("J1", InvestmentAction.JOURNAL, 0L, date = LocalDate(2024, 1, 10), symbol = null, memo = "Journal: 250.00 moved from CASH to MARGIN"),
            row("J2", InvestmentAction.JOURNAL, 0L, date = LocalDate(2024, 1, 11), memo = "Journal: 5 AAPL moved from CASH to MARGIN")
        )
        val result = repository.importInvestmentTransactions(account, rows)

        assertEquals(3, result.imported)
        assertEquals(emptyList(), result.notApplied)
        assertEquals(listOf(Triple(10.0, 1000_00L, LocalDate(2024, 1, 5).toStoredMillis())), lots())
        val journals = cashRows().filter { it.type == "JOURNAL" }
        assertEquals(
            listOf(
                Cash(0L, "Journal: 250.00 moved from CASH to MARGIN", "JOURNAL", "J1", null),
                Cash(0L, "Journal: 5 AAPL moved from CASH to MARGIN", "JOURNAL", "J2", null)
            ),
            journals.map { it.copy(categoryId = null) }
        )
        // Filed as a transfer, so it never shows up as uncategorized spending.
        assertTrue(journals.all { it.categoryId != null })
        assertEquals(-1000_00L, cashRows().sumOf { it.amount })

        val again = repository.importInvestmentTransactions(account, rows)
        assertEquals(0, again.imported)
        assertEquals(3, again.duplicates)
    }
}
