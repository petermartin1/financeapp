package com.financeapp.data.repository

import com.financeapp.db.schema.OtherGains
import com.financeapp.db.schema.ShortSales
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.model.InvestmentAction.BUY
import com.financeapp.domain.model.InvestmentAction.BUY_TO_COVER
import com.financeapp.domain.model.InvestmentAction.SELL_SHORT
import com.financeapp.domain.model.InvestmentAction.SPLIT
import com.financeapp.domain.model.InvestmentImportResult
import com.financeapp.domain.model.SnapshotType
import com.financeapp.domain.model.TimeRange
import com.financeapp.domain.reporting.computeNetWorth
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.InMemoryPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import com.financeapp.test.mockYahooClient
import com.financeapp.test.respondJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Short sales and covers from brokerage files (TODO 3.7). */
@OptIn(ExperimentalCoroutinesApi::class)
class ShortSaleImportTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private var account = 0L

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        transactions = TransactionRepositoryImpl(database, UnconfinedTestDispatcher())
        account = database.insertAccountRow()
        accounts = AccountRepositoryImpl(database, UnconfinedTestDispatcher()) // after the row: it caches the list
    }

    @AfterTest
    fun tearDown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private fun performance(): PerformanceRepositoryImpl {
        val (client, _) = mockYahooClient { respondJson("{}") }
        return PerformanceRepositoryImpl(database, repository, QuoteRepositoryImpl(client, repository, InMemoryPreferencesStore()))
    }

    private fun day(month: Int, day: Int) = LocalDate(2024, month, day)

    private fun row(id: String, action: InvestmentAction, date: LocalDate, shares: Double, cents: Long, ratio: Double? = null) =
        ImportedInvestmentTransaction(id, date, action, "AAPL", "Apple Inc.", shares, cents, splitRatio = ratio)

    private suspend fun import(vararg rows: ImportedInvestmentTransaction): InvestmentImportResult =
        repository.importInvestmentTransactions(account, rows.toList())

    private suspend fun applied(vararg rows: ImportedInvestmentTransaction) =
        assertEquals(emptyList(), import(*rows).notApplied)

    private suspend fun refused(vararg rows: ImportedInvestmentTransaction): String {
        val before = everything()
        val message = import(*rows).notApplied.single()
        assertEquals(before, everything(), "a refused row writes nothing")
        return message
    }

    /** The rows of the tables a short trade touches. */
    private fun everything() = transaction(database) {
        listOf(ShortSales, OtherGains, Transactions).map { table ->
            table.selectAll().orderBy(table.id).map { r -> table.columns.map { r[it].toString() } }
        }
    }

    private suspend fun open() = repository.getShortTrades().sales.filter { it.isOpen }.sortedBy { it.openedDate }.map { it.shares to it.proceeds }
    private suspend fun gains() = repository.getOtherGains().map { listOf(it.shares, it.proceeds, it.costBasis) }

    private fun cash() = transaction(database) {
        Transactions.selectAll().orderBy(Transactions.id).map { Triple(it[Transactions.memo], it[Transactions.transactionType], it[Transactions.amount]) }
    }

    @Test
    fun `a symbol only sold short can be declared identical to another`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        assertEquals(listOf("AAPL"), com.financeapp.ui.reports.loadIdenticalSymbols(repository).available)
    }

    @Test
    fun `a short sale adds to the cash and is owed, without a holding`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))

        assertEquals(listOf(Triple("Sell short AAPL", "SHORT", 1_000_00L)), cash())
        assertEquals(listOf(10.0 to 1_000_00L), open())
        assertEquals(emptyList(), repository.getAllHoldings())
        assertEquals(emptyList(), gains(), "no gain until it is covered")
    }

    @Test
    fun `a cover closes the oldest short sale first and its gain is what the short brought less the cover's cost`() = runTest {
        applied(
            row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00), row("S2", SELL_SHORT, day(2, 5), 10.0, 1_500_00),
            row("C1", BUY_TO_COVER, day(3, 5), 14.0, 1_400_01)
        )

        assertEquals(listOf(6.0 to 900_00L), open())
        assertEquals(listOf(listOf(10.0, 1_000_00L, 1_000_01L), listOf(4.0, 600_00L, 400_00L)), gains())
        assertEquals(listOf(day(1, 5), day(2, 5)).map { it.toStoredMillis() }, repository.getOtherGains().map { it.startDate })
        assertEquals(Triple("Buy to cover AAPL", "COVER", -1_400_01L), cash().last())
        assertEquals(emptyList(), repository.getAllHoldings())
    }

    @Test
    fun `covering more than is open, or with nothing open, is refused`() = runTest {
        assertTrue("no short sale" in refused(row("C1", BUY_TO_COVER, day(3, 5), 1.0, 100_00)))
        applied(row("S1", SELL_SHORT, day(2, 5), 10.0, 1_000_00))
        assertTrue("only 10" in refused(row("C2", BUY_TO_COVER, day(3, 5), 10.5, 100_00)))
        assertTrue("no short sale" in refused(row("C3", BUY_TO_COVER, day(1, 5), 1.0, 100_00)), "the short was sold later")
    }

    @Test
    fun `a same-day short and cover apply in that order whatever the file's order`() = runTest {
        applied(row("C1", BUY_TO_COVER, day(1, 5), 10.0, 900_00), row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        assertEquals(listOf(listOf(10.0, 1_000_00L, 900_00L)), gains())
    }

    @Test
    fun `importing the same file again changes nothing, even with the cash rows deleted`() = runTest {
        val file = arrayOf(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00), row("C1", BUY_TO_COVER, day(3, 5), 4.0, 300_00))
        applied(*file)
        assertEquals(2, import(*file).duplicates)
        for (id in transaction(database) { Transactions.selectAll().map { it[Transactions.id].value.toLong() } }) transactions.deleteTransaction(id)
        val before = everything()

        assertEquals(2, import(*file).duplicates)

        assertEquals(before, everything())
    }

    @Test
    fun `a trade that would break oldest-first order against a recorded cover is refused`() = runTest {
        applied(row("S2", SELL_SHORT, day(2, 5), 10.0, 1_000_00), row("C2", BUY_TO_COVER, day(4, 5), 5.0, 400_00))
        assertTrue("oldest" in refused(row("S1", SELL_SHORT, day(1, 5), 5.0, 600_00)))
        assertTrue("oldest" in refused(row("C1", BUY_TO_COVER, day(3, 5), 5.0, 500_00)))
        applied(row("S3", SELL_SHORT, day(3, 6), 5.0, 600_00))
    }

    @Test
    fun `a split while a short is open scales the shares owed, and older trades come in at the new count`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00), row("SP", SPLIT, day(2, 1), 0.0, 0, 2.0))
        assertEquals(listOf(20.0 to 1_000_00L), open())

        applied(row("S2", SELL_SHORT, day(1, 6), 3.0, 330_00))
        assertEquals(listOf(20.0 to 1_000_00L, 6.0 to 330_00L), open())
        // 5 shares then are 10 now; the gain is kept in the file's shares.
        applied(row("C1", BUY_TO_COVER, day(1, 20), 5.0, 400_00))
        assertEquals(listOf(10.0 to 500_00L, 6.0 to 330_00L), open())
        assertEquals(listOf(listOf(5.0, 500_00L, 400_00L)), gains())
        assertEquals(1, import(row("SP", SPLIT, day(2, 1), 0.0, 0, 2.0)).duplicates)
    }

    @Test
    fun `a split scales the shares held and owed together, once even if listed for each sub-account`() = runTest {
        applied(row("B1", BUY, day(1, 4), 4.0, 400_00), row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00), row("SP", SPLIT, day(2, 1), 0.0, 0, 2.0))
        assertEquals(8.0, repository.getAllHoldings().single().shares)
        assertTrue("already" in refused(row("SP2", SPLIT, day(2, 1), 0.0, 0, 2.0)))
        assertEquals(listOf(20.0 to 1_000_00L), open())
    }

    @Test
    fun `a split is refused when covers since it are recorded, or it pays cash in lieu while a short is open`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        assertTrue("cash in lieu" in refused(row("SP", SPLIT, day(2, 1), 15.0, 5_00, 1.55)))
        applied(row("C1", BUY_TO_COVER, day(3, 5), 4.0, 300_00))
        assertTrue("cover" in refused(row("SP", SPLIT, day(2, 1), 0.0, 0, 2.0)))
    }

    @Test
    fun `undoing a cover owes the shares again and removes its cash, then the short can be undone and both imported again`() = runTest {
        val file = arrayOf(
            row("S1", SELL_SHORT, day(1, 5), 3.0, 1_000_00), row("S2", SELL_SHORT, day(1, 6), 3.0, 1_000_01),
            row("C1", BUY_TO_COVER, day(3, 5), 4.0, 300_00), row("C2", BUY_TO_COVER, day(3, 6), 1.0, 100_00)
        )
        applied(*file)
        val done = gains()
        val shorts = repository.getShortTrades().sales.sortedBy { it.openedDate }
        val (first, second, last) = repository.getOtherGains().map { it.id }

        assertTrue("cover" in assertFailsWith<IllegalArgumentException> { repository.undoShortSale(shorts[0].id) }.message!!)
        assertTrue("later cover" in assertFailsWith<IllegalArgumentException> { repository.undoShortCover(first) }.message!!)
        repository.undoShortCover(last)
        repository.undoShortCover(second)

        assertEquals(listOf(3.0 to 1_000_00L, 3.0 to 1_000_01L), open())
        assertEquals(emptyList(), gains())
        assertEquals(listOf(1_000_00L, 1_000_01L), cash().map { it.third })
        shorts.forEach { repository.undoShortSale(it.id) }
        assertEquals(emptyList(), cash())
        applied(*file)
        assertEquals(done, gains())
    }

    @Test
    fun `undoing a cover made before a split brings the shares back at their count since the split`() = runTest {
        applied(
            row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00), row("C1", BUY_TO_COVER, day(1, 20), 4.0, 300_00),
            row("SP", SPLIT, day(2, 1), 0.0, 0, 2.0)
        )
        assertEquals(listOf(12.0 to 600_00L), open())

        repository.undoShortCover(repository.getOtherGains().single().id)

        assertEquals(listOf(20.0 to 1_000_00L), open())
    }

    @Test
    fun `a trade whose cash row is reconciled can't be undone`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 3.0, 1_000_00), row("C1", BUY_TO_COVER, day(3, 5), 1.0, 300_00))
        transaction(database) { Transactions.update { it[isReconciled] = true } }
        val before = everything()

        val message = assertFailsWith<IllegalArgumentException> { repository.undoShortCover(repository.getOtherGains().single().id) }.message!!

        assertTrue("reconciled" in message, message)
        assertEquals(before, everything())
    }

    @Test
    fun `deleting the account deletes its short sales and covers`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 3.0, 1_000_00), row("C1", BUY_TO_COVER, day(3, 5), 1.0, 300_00))
        assertEquals(2, accounts.getDeletionSummary(account).shortTrades)
        accounts.deleteAccount(account)
        assertEquals(listOf(emptyList(), emptyList(), emptyList<List<String>>()), everything())
    }

    @Test
    fun `an open short is owed at the current price, else at what it was sold for`() = runTest {
        applied(row("B1", BUY, day(1, 4), 1.0, 90_00), row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        suspend fun worth() = repository.getPositions().first().let { computeNetWorth(accounts.getAccountsWithBalances().first(), it.holdings, it.shorts) }
        assertEquals(910_00L, accounts.getAccountsWithBalances().first().single().balance)
        assertEquals(1_000_00L - 90_00 + 90_00 - 1_000_00, worth())
        val unpriced = repository.getShortPositions().first().single()
        assertEquals(null, unpriced.marketValue)
        assertTrue(unpriced.alsoHeld)

        repository.updatePrice("AAPL", 110_00, day(2, 1).toStoredMillis())

        assertEquals(1_000_00L - 90_00 + 110_00 - 1_100_00, worth())
        val short = repository.getShortPositions().first().single()
        assertEquals(listOf<Long?>(1_100_00, -100_00), listOf(short.marketValue, short.gainLoss))
    }

    @Test
    fun `a short sale follows a changed symbol with its splits, so it can be covered and undone`() = runTest {
        applied(
            row("B1", BUY, day(1, 4), 4.0, 400_00), row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00),
            row("C1", BUY_TO_COVER, day(1, 8), 4.0, 300_00), row("SP", SPLIT, day(2, 1), 0.0, 0, 2.0)
        )
        repository.updateHolding(repository.getAllHoldings().single().copy(symbol = "NEW"))

        repository.undoShortCover(repository.getOtherGains().single().id)

        assertEquals(listOf(20.0 to 1_000_00L), open())
        assertEquals(listOf("NEW"), repository.getShortPositions().first().map { it.symbol })
    }

    @Test
    fun `a manual price of a symbol only sold short is kept until it is covered`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        val other = repository.addHoldingPurchase(account, "MSFT", null, 1.0, 1_00, 0L, null, null)
        repository.setManualPrice("AAPL", 110_00, day(2, 1).toStoredMillis())
        repository.deleteHolding(other)
        assertEquals(setOf("AAPL"), repository.getManuallyPricedSymbols())
        applied(row("C1", BUY_TO_COVER, day(3, 5), 10.0, 300_00))
        assertEquals(emptySet(), repository.getManuallyPricedSymbols())
    }

    @Test
    fun `the basis-reported mark of a cover is kept on the cover`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 3.0, 1_000_00), row("C1", BUY_TO_COVER, day(3, 5), 1.0, 300_00))
        repository.setSaleCovered(-repository.getOtherGains().single().id, true)
        assertTrue(repository.getOtherGains().single().covered)
    }

    @Test
    fun `snapshots take off what is owed, and performance counts a short's gain as it is made`() = runTest {
        val performance = performance()
        suspend fun snapshot(price: Long) {
            repository.updatePrice("AAPL", price, day(2, 1).toStoredMillis())
            Thread.sleep(5)
            performance.createPortfolioSnapshot(SnapshotType.DAILY)
            Thread.sleep(5)
        }
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        snapshot(100_00)
        val first = performance.getLatestPortfolioSnapshot()!!
        assertEquals(listOf(-1_000_00L, -1_000_00L, 0L), listOf(first.totalValue, first.totalCostBasis, first.unpricedCostBasis))
        snapshot(90_00)
        assertEquals(100_00L, performance.calculatePerformanceMetrics(TimeRange.ALL_TIME)!!.totalReturn)
        assertEquals(100_00L, performance.getPerformanceSummary().totalGainLoss)

        // 4 covered at $80 (a further $40 since the snapshot) and the rest now at $85 ($30).
        applied(row("C1", BUY_TO_COVER, day(3, 5), 4.0, 320_00))
        snapshot(85_00)
        assertEquals(170_00L, performance.calculatePerformanceMetrics(TimeRange.ALL_TIME)!!.totalReturn)
        applied(row("C2", BUY_TO_COVER, day(3, 6), 6.0, 480_00))
        snapshot(70_00)
        assertEquals(200_00L, performance.calculatePerformanceMetrics(TimeRange.ALL_TIME)!!.totalReturn)
        assertEquals(200_00L, repository.getOtherGains().sumOf { it.gainLoss })
    }

    @Test
    fun `an unpriced short counts at what it was sold for in a snapshot`() = runTest {
        applied(row("S1", SELL_SHORT, day(1, 5), 10.0, 1_000_00))
        performance().let {
            it.createPortfolioSnapshot(SnapshotType.DAILY)
            assertEquals(0L to -1_000_00L, it.getLatestPortfolioSnapshot()!!.let { s -> s.totalValue to s.unpricedCostBasis })
        }
    }
}
