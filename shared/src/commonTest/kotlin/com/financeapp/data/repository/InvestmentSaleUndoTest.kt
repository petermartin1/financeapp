package com.financeapp.data.repository

import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.Tags
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.HoldingLot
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
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Undoing a recorded sale puts the shares, cost and cash back as they were (TODO 3.5). */
@OptIn(ExperimentalCoroutinesApi::class)
class InvestmentSaleUndoTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private var cashChanges = 0

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher(), onCashChanged = { cashChanges++ })
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private fun day(y: Int, m: Int, d: Int) = LocalDate(y, m, d).toStoredMillis()

    /** VTI in a new account: 10 shares for $1,000 (2020-01-15, with notes) and 10 for $2,000 (2021-06-01). */
    private suspend fun twoLots(): Pair<Long, Long> {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00L, day(2020, 1, 15), "First", "IRA rollover")
        repository.insertHoldingLot(HoldingLot(holdingId = holdingId, acquiredDate = day(2021, 6, 1), purpose = "Second", shares = 10.0, costBasis = 2_000_00L))
        return account to holdingId
    }

    /** The lots as comparable values, without ids. */
    private suspend fun lotSnapshot(holdingId: Long) = repository.getLots(holdingId).first()
        .map { listOf(it.acquiredDate, it.purpose, it.shares, it.costBasis, it.notes) }
        .sortedBy { it[0] as Long }

    private fun sellRows() = transaction(database) {
        Transactions.selectAll().where { Transactions.transactionType eq "SELL" }.toList()
    }

    private fun allCashRowCount() = transaction(database) { Transactions.selectAll().count() }

    @Test
    fun `undoing a FIFO sale over two lots restores both lots, the totals and removes the Sell credit`() = runTest {
        val (_, holdingId) = twoLots()
        val before = lotSnapshot(holdingId)
        val cashBefore = allCashRowCount()

        val sales = repository.sellShares(holdingId, 15.0, 3_000_00L, day(2023, 3, 1), depositToCash = true)
        assertEquals(1, sellRows().size)
        val changesAfterSale = cashChanges

        repository.undoSale(sales.last().id)

        assertEquals(before, lotSnapshot(holdingId))
        val holding = repository.getHoldingById(holdingId)!!
        assertEquals(20.0, holding.shares, 1e-9)
        assertEquals(3_000_00L, holding.costBasis)
        assertEquals(emptyList(), repository.getSales(holdingId).first())
        assertEquals(emptyList(), repository.getAllSales())
        assertEquals(0, sellRows().size)
        assertEquals(cashBefore, allCashRowCount(), "only the Sell credit goes")
        assertTrue(cashChanges > changesAfterSale, "registers refresh after the credit is removed")
    }

    @Test
    fun `undoing a partial sale adds the shares back to the same lot`() = runTest {
        val (_, holdingId) = twoLots()
        val lotIds = repository.getLots(holdingId).first().map { it.id }.toSet()
        val before = lotSnapshot(holdingId)

        val sale = repository.sellShares(holdingId, 4.0, 900_00L, day(2023, 3, 1)).single()
        repository.undoSale(sale.id)

        assertEquals(lotIds, repository.getLots(holdingId).first().map { it.id }.toSet())
        assertEquals(before, lotSnapshot(holdingId))
    }

    @Test
    fun `undo removes only that sale and leaves other sales and cash alone`() = runTest {
        val (_, holdingId) = twoLots()
        val first = repository.sellShares(holdingId, 3.0, 600_00L, day(2023, 3, 1), depositToCash = true)
        val second = repository.sellShares(holdingId, 2.0, 500_00L, day(2023, 4, 1), depositToCash = true)

        repository.undoSale(first.single().id)

        assertEquals(second, repository.getSales(holdingId).first())
        val credits = sellRows()
        assertEquals(1, credits.size)
        assertEquals(500_00L, credits.single()[Transactions.amount])
        val holding = repository.getHoldingById(holdingId)!!
        assertEquals(18.0, holding.shares, 1e-9)
        assertEquals(3_000_00L - 200_00L, holding.costBasis)
    }

    @Test
    fun `a sale without a deposit leaves the cash alone when undone`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00L, day(2020, 1, 15), null, null, paidFromCash = true)
        val cashBefore = allCashRowCount()
        val sale = repository.sellShares(holdingId, 10.0, 1_500_00L, day(2023, 3, 1)).single()
        val changes = cashChanges

        repository.undoSale(sale.id)

        assertEquals(cashBefore, allCashRowCount(), "the Buy debit stays")
        assertEquals(changes, cashChanges, "no cash changed")
        assertEquals(10.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
    }

    @Test
    fun `two sales from one lot undone newest first give back the original lot`() = runTest {
        val (_, holdingId) = twoLots()
        val before = lotSnapshot(holdingId)
        val a = repository.sellShares(holdingId, 4.0, 800_00L, day(2023, 3, 1)).single()
        val b = repository.sellShares(holdingId, 6.0, 1_300_00L, day(2023, 4, 1)).single() // uses up the first lot

        repository.undoSale(b.id)
        repository.undoSale(a.id)

        assertEquals(before, lotSnapshot(holdingId))
    }

    @Test
    fun `two sales from one lot undone oldest first give back the original lot`() = runTest {
        val (_, holdingId) = twoLots()
        val before = lotSnapshot(holdingId)
        val a = repository.sellShares(holdingId, 4.0, 800_00L, day(2023, 3, 1)).single()
        val b = repository.sellShares(holdingId, 6.0, 1_300_00L, day(2023, 4, 1)).single()

        repository.undoSale(a.id)
        repository.undoSale(b.id)

        assertEquals(before, lotSnapshot(holdingId))
    }

    @Test
    fun `a fully sold holding stays listed and undoing its sale brings the shares back`() = runTest {
        val (account, holdingId) = twoLots()
        val sales = repository.sellShares(holdingId, 20.0, 5_000_00L, day(2023, 3, 1), depositToCash = true)

        val sold = repository.getPortfolio().first().single { it.holding.id == holdingId }
        assertEquals(0.0, sold.holding.shares, 1e-9)
        assertEquals(2, repository.getSales(holdingId).first().size, "its sales history stays reachable")

        repository.undoSale(sales.first().id)

        assertEquals(20.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
        assertEquals(account, repository.getHoldingById(holdingId)!!.accountId)
        assertEquals(0, sellRows().size)
    }

    @Test
    fun `undoing a sale of a deleted holding recreates the holding`() = runTest {
        val (account, holdingId) = twoLots()
        val before = lotSnapshot(holdingId)
        val sales = repository.sellShares(holdingId, 20.0, 5_000_00L, day(2023, 3, 1))
        repository.deleteHolding(holdingId)

        repository.undoSale(sales.first().id)

        val holding = repository.getHoldingsByAccount(account).first().single()
        assertEquals("VTI", holding.symbol)
        assertEquals(20.0, holding.shares, 1e-9)
        assertEquals(3_000_00L, holding.costBasis)
        assertEquals(before, lotSnapshot(holding.id))
    }

    @Test
    fun `a reconciled Sell credit blocks the undo and nothing changes`() = runTest {
        val (_, holdingId) = twoLots()
        val sales = repository.sellShares(holdingId, 5.0, 1_000_00L, day(2023, 3, 1), depositToCash = true)
        transaction(database) {
            Transactions.update({ Transactions.transactionType eq "SELL" }) { it[Transactions.isReconciled] = true }
        }
        val lots = lotSnapshot(holdingId)

        val error = assertFailsWith<IllegalArgumentException> { repository.undoSale(sales.single().id) }

        assertTrue(error.message!!.contains("reconciled"), error.message)
        assertEquals(lots, lotSnapshot(holdingId))
        assertEquals(sales, repository.getSales(holdingId).first())
        assertEquals(1, sellRows().size)
    }

    @Test
    fun `a tagged Sell credit is removed with its tags`() = runTest {
        val (_, holdingId) = twoLots()
        val sale = repository.sellShares(holdingId, 5.0, 1_000_00L, day(2023, 3, 1), depositToCash = true).single()
        transaction(database) {
            val tag = Tags.insertAndGetId { it[Tags.name] = "brokerage" }
            val credit = Transactions.selectAll().where { Transactions.transactionType eq "SELL" }.single()[Transactions.id]
            TransactionTags.insert { it[transactionId] = credit; it[tagId] = tag }
        }

        repository.undoSale(sale.id)

        assertEquals(0, sellRows().size)
        assertEquals(0L, transaction(database) { TransactionTags.selectAll().count() })
    }

    @Test
    fun `a Sell credit deleted from the register doesn't stop the undo`() = runTest {
        val (_, holdingId) = twoLots()
        val sale = repository.sellShares(holdingId, 5.0, 1_000_00L, day(2023, 3, 1), depositToCash = true).single()
        assertNotNull(sale.cashTransactionId)
        transaction(database) { Transactions.deleteWhere { Transactions.transactionType eq "SELL" } }

        repository.undoSale(sale.id)

        assertEquals(20.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
        assertEquals(emptyList(), repository.getAllSales())
    }

    @Test
    fun `undoing a sale that no longer exists is refused`() = runTest {
        assertFailsWith<IllegalArgumentException> { repository.undoSale(12345L) }
    }

    @Test
    fun `a sale recorded before undo support puts its shares back as a lot and leaves the cash`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 5.0, 500_00L, day(2021, 1, 1), null, null)
        val legacyId = transaction(database) {
            LotSales.insertAndGetId {
                it[LotSales.accountId] = account.toInt()
                it[LotSales.symbol] = "VTI"
                it[LotSales.acquiredDate] = day(2020, 1, 15)
                it[LotSales.saleDate] = day(2023, 3, 1)
                it[LotSales.shares] = 10.0
                it[LotSales.costBasis] = 1_000_00L
                it[LotSales.proceeds] = 2_000_00L
                it[LotSales.lotPurpose] = "First"
            }.value.toLong()
        }
        val legacy = repository.getSales(holdingId).first().single()
        assertEquals(null, legacy.cashTransactionId)

        repository.undoSale(legacyId)

        assertEquals(
            listOf(listOf(day(2020, 1, 15), "First", 10.0, 1_000_00L, null), listOf(day(2021, 1, 1), null, 5.0, 500_00L, null)),
            lotSnapshot(holdingId)
        )
        assertEquals(15.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
        assertEquals(emptyList(), repository.getAllSales())
    }

    @Test
    fun `an undone imported sale is applied again by re-importing the statement`() = runTest {
        val account = database.insertAccountRow()
        val rows = listOf(
            ImportedInvestmentTransaction("B1", LocalDate(2024, 1, 5), InvestmentAction.BUY, "AAPL", null, 10.0, 1_500_00L),
            ImportedInvestmentTransaction("S1", LocalDate(2024, 2, 10), InvestmentAction.SELL, "AAPL", null, 4.0, 999_00L)
        )
        repository.importInvestmentTransactions(account, rows)
        val holding = repository.getHoldingsByAccount(account).first().single()
        val sale = repository.getSales(holding.id).first().single()
        assertNotNull(sale.cashTransactionId)

        repository.undoSale(sale.id)
        assertEquals(10.0, repository.getHoldingById(holding.id)!!.shares, 1e-9)
        assertEquals(0, sellRows().size)

        val again = repository.importInvestmentTransactions(account, rows)
        assertEquals(1, again.imported)
        assertEquals(6.0, repository.getHoldingById(holding.id)!!.shares, 1e-9)
        assertEquals(1, sellRows().size)
    }

    @Test
    fun `every lot row of one sale shares a group and the Sell credit`() = runTest {
        val (_, holdingId) = twoLots()
        val sales = repository.sellShares(holdingId, 15.0, 3_000_00L, day(2023, 3, 1), depositToCash = true)

        assertEquals(1, sales.map { it.saleGroupId }.distinct().size)
        assertNotNull(sales.first().saleGroupId)
        val creditId = sellRows().single()[Transactions.id].value.toLong()
        sales.forEach { assertEquals(creditId, it.cashTransactionId) }
        assertEquals(sales, repository.getSales(holdingId).first().sortedBy { it.acquiredDate })
    }

    @Test
    fun `a Sell credit moved to another account blocks the undo and nothing changes`() = runTest {
        val (_, holdingId) = twoLots()
        val other = database.insertAccountRow("Checking", "CHECKING")
        val sale = repository.sellShares(holdingId, 5.0, 1_000_00L, day(2023, 3, 1), depositToCash = true).single()
        transaction(database) {
            Transactions.update({ Transactions.transactionType eq "SELL" }) { it[Transactions.accountId] = other.toInt() }
        }

        val error = assertFailsWith<IllegalArgumentException> { repository.undoSale(sale.id) }

        assertTrue(error.message!!.contains("another account"), error.message)
        assertEquals(15.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
        assertEquals(1, sellRows().size)
    }

    @Test
    fun `undoing a sale after the holding's symbol changed puts the shares back in that holding`() = runTest { // TODO 7.11
        val (account, holdingId) = twoLots()
        val before = lotSnapshot(holdingId)
        val sales = repository.sellShares(holdingId, 20.0, 5_000_00L, day(2023, 3, 1), depositToCash = true)

        repository.updateHolding(repository.getHoldingById(holdingId)!!.copy(symbol = "VTINEW"))
        assertEquals(2, repository.getSales(holdingId).first().size, "the sales stay with the holding")
        repository.undoSale(sales.first().id)

        assertEquals(listOf(holdingId), repository.getHoldingsByAccount(account).first().map { it.id })
        assertEquals(before, lotSnapshot(holdingId))
    }

    @Test
    fun `a split recorded before the symbol changed still blocks undoing an earlier sale`() = runTest { // TODO 7.11
        val (account, holdingId) = twoLots()
        val sale = repository.sellShares(holdingId, 5.0, 1_000_00L, day(2023, 3, 1)).first()
        repository.importInvestmentTransactions(account, listOf(
            ImportedInvestmentTransaction("SP", LocalDate(2023, 6, 1), InvestmentAction.SPLIT, "VTI", null, 0.0, 0L, splitRatio = 2.0)
        ))
        repository.updateHolding(repository.getHoldingById(holdingId)!!.copy(symbol = "VTINEW"))

        assertFailsWith<IllegalArgumentException> { repository.undoSale(sale.id) }
        assertEquals(30.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
    }

    @Test
    fun `proceeds spread over many lots never go negative and add up`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 1.0, 1_00L, day(2020, 1, 1), null, null)
        repeat(2) { repository.addHoldingPurchase(account, "VTI", null, 1.0, 1_00L, day(2020, 1, 2 + it), null, null) }
        repository.addHoldingPurchase(account, "VTI", null, 0.01, 1_00L, day(2020, 1, 9), null, null)

        val sales = repository.sellShares(holdingId, 3.01, 2L, day(2023, 3, 1))

        assertEquals(2L, sales.sumOf { it.proceeds })
        assertTrue(sales.all { it.proceeds >= 0L }, sales.map { it.proceeds }.toString())
    }

    @Test
    fun `a purchase that cost nothing writes no cash row`() = runTest {
        repository.addHoldingPurchase(database.insertAccountRow(), "GIFT", null, 1.0, 0L, day(2020, 1, 1), null, null, paidFromCash = true)

        assertEquals(0L, allCashRowCount())
    }
}
