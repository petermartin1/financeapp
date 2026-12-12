package com.financeapp.data.repository

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.DividendEvents
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.db.schema.SecurityPrices
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import app.cash.turbine.test
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** InvestmentRepositoryImpl against a real in-memory H2 database (FK enforcement on). */
@OptIn(ExperimentalCoroutinesApi::class)
class InvestmentRepositoryIntegrationTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private val tz = TimeZone.currentSystemDefault()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private fun local(y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0) =
        LocalDateTime(y, mo, d, h, mi).toInstant(tz).toEpochMilliseconds()

    private suspend fun holding(accountId: Long, symbol: String, shares: Double = 10.0, cost: Long = 1_000_00L, name: String? = null) =
        repository.insertHolding(Holding(accountId = accountId, symbol = symbol, name = name, shares = shares, costBasis = cost))

    // --- holdings by account / portfolio ---

    @Test
    fun `holdings by account only lists that account's holdings`() = runTest {
        val taxable = database.insertAccountRow("Taxable")
        val ira = database.insertAccountRow("IRA")
        holding(taxable, "VTI")
        holding(ira, "BND")

        val symbols = repository.getHoldingsByAccount(ira).first().map { it.symbol }

        assertEquals(listOf("BND"), symbols)
    }

    @Test
    fun `holdings by account re-emits after a holding is added`() = runTest {
        val account = database.insertAccountRow()
        repository.getHoldingsByAccount(account).test {
            assertEquals(emptyList(), awaitItem())
            holding(account, "VTI")
            assertEquals(listOf("VTI"), awaitItem().map { it.symbol })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `portfolio uses the most recent price and the account's name`() = runTest {
        val account = database.insertAccountRow("Fidelity IRA")
        holding(account, "VTI", shares = 2.0)
        repository.updatePrice("VTI", 200_00L, local(2026, 3, 2, 12))
        repository.updatePrice("VTI", 250_00L, local(2026, 3, 3, 12))
        repository.updatePrice("VTI", 150_00L, local(2026, 3, 1, 12)) // older, inserted last

        val row = repository.getPortfolio().first().single()

        assertEquals(250_00L, row.currentPrice)
        assertEquals("Fidelity IRA", row.accountName)
        assertEquals(500_00L, row.marketValue)
    }

    @Test
    fun `a holding without any price has no market value in the portfolio`() = runTest {
        holding(database.insertAccountRow(), "NEWCO")

        val row = repository.getPortfolio().first().single()

        assertNull(row.currentPrice)
        assertNull(row.marketValue)
        assertNull(row.gainLoss)
    }

    @Test
    fun `the portfolio re-emits when a price changes`() = runTest {
        holding(database.insertAccountRow(), "VTI", shares = 1.0)
        repository.getPortfolio().test {
            assertNull(awaitItem().single().currentPrice)
            repository.updatePrice("VTI", 123_45L, local(2026, 3, 3, 12))
            assertEquals(123_45L, awaitItem().single().currentPrice)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- paying for a purchase from the account's cash (TODO 0.4) ---

    private fun deposit(accountId: Long, cents: Long) = transaction(database) {
        Transactions.insert {
            it[Transactions.accountId] = accountId.toInt()
            it[date] = 0L
            it[amount] = cents
            it[createdAt] = 0L
            it[updatedAt] = 0L
        }
    }

    private fun cashRows(accountId: Long) = transaction(database) {
        Transactions.selectAll().where { Transactions.accountId eq accountId.toInt() }.orderBy(Transactions.id).toList()
    }

    private fun categoryType(row: org.jetbrains.exposed.v1.core.ResultRow) = transaction(database) {
        row[Transactions.categoryId]?.let { id -> Categories.selectAll().where { Categories.id eq id }.single()[Categories.type] }
    }

    @Test
    fun `a purchase paid from cash debits the account so the money is not counted twice`() = runTest {
        val account = database.insertAccountRow()
        deposit(account, 10_000_00L) // funded by transfer

        val id = repository.addHoldingPurchase(
            account, "vti", null, 40.0, 10_000_00L, local(2026, 3, 2), null, null, paidFromCash = true
        )

        val buy = cashRows(account).last()
        assertEquals(-10_000_00L, buy[Transactions.amount])
        assertEquals(local(2026, 3, 2), buy[Transactions.date])
        assertEquals("Buy VTI", buy[Transactions.memo])
        assertEquals("BUY", buy[Transactions.transactionType])
        // A buy moves money within the account: it is neither income nor expense.
        assertEquals("TRANSFER", categoryType(buy))
        val cash = cashRows(account).sumOf { it[Transactions.amount] }
        assertEquals(10_000_00L, cash + repository.getHoldingById(id)!!.costBasis)
    }

    @Test
    fun `a lot paid from cash debits the holding's account`() = runTest {
        val account = database.insertAccountRow("Taxable")
        val other = database.insertAccountRow("IRA")
        val id = repository.addHoldingPurchase(account, "VTI", null, 1.0, 100_00L, 1L, null, null)

        repository.insertHoldingLot(
            HoldingLot(holdingId = id, acquiredDate = local(2026, 4, 1), purpose = null, shares = 2.0, costBasis = 250_00L),
            paidFromCash = true
        )

        val buy = cashRows(account).single()
        assertEquals(-250_00L, buy[Transactions.amount])
        assertEquals(local(2026, 4, 1), buy[Transactions.date])
        assertEquals("Buy VTI", buy[Transactions.memo])
        assertEquals("TRANSFER", categoryType(buy))
        assertTrue(cashRows(other).isEmpty())
    }

    @Test
    fun `paying from cash tells the registers and balances to refresh`() = runTest {
        var refreshes = 0
        val repo = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher(), onCashChanged = { refreshes++ })
        val account = database.insertAccountRow()

        val id = repo.addHoldingPurchase(account, "VTI", null, 1.0, 100_00L, 1L, null, null)
        assertEquals(0, refreshes)
        repo.addHoldingPurchase(account, "VTI", null, 1.0, 100_00L, 1L, null, null, paidFromCash = true)
        repo.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 2L, purpose = null, shares = 1.0, costBasis = 1L), paidFromCash = true)

        assertEquals(2, refreshes)
    }

    @Test
    fun `positions entered without paying from cash write no transaction`() = runTest {
        val account = database.insertAccountRow()
        val id = repository.addHoldingPurchase(account, "VTI", null, 1.0, 100_00L, 1L, null, null, paidFromCash = false)
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 2L, purpose = null, shares = 1.0, costBasis = 1L))

        assertTrue(cashRows(account).isEmpty())
    }

    @Test
    fun `a lot for a missing holding writes no cash debit`() = runTest {
        val account = database.insertAccountRow()

        runCatching {
            repository.insertHoldingLot(
                HoldingLot(holdingId = 9_999, acquiredDate = 1L, purpose = null, shares = 1.0, costBasis = 100_00L),
                paidFromCash = true
            )
        }

        assertTrue(cashRows(account).isEmpty())
        assertTrue(transaction(database) { Transactions.selectAll().empty() })
    }

    // --- purchases ---

    @Test
    fun `a purchase trims and upper-cases the symbol and drops a blank name`() = runTest {
        val account = database.insertAccountRow()

        val id = repository.addHoldingPurchase(account, "  vti ", "   ", 1.5, 300_00L, local(2026, 1, 2), null, null)

        val stored = repository.getHoldingById(id)!!
        assertEquals("VTI", stored.symbol)
        assertNull(stored.name)
        assertEquals(1.5, stored.shares, 1e-9)
        assertEquals(300_00L, stored.costBasis)
    }

    @Test
    fun `a later purchase fills in a name the holding did not have`() = runTest {
        val account = database.insertAccountRow()
        val id = repository.addHoldingPurchase(account, "VTI", null, 1.0, 100_00L, 1L, null, null)

        repository.addHoldingPurchase(account, "VTI", "Vanguard Total Market", 1.0, 100_00L, 2L, null, null)

        assertEquals("Vanguard Total Market", repository.getHoldingById(id)!!.name)
    }

    @Test
    fun `the same symbol in two accounts is two separate holdings`() = runTest {
        val a = repository.addHoldingPurchase(database.insertAccountRow("A"), "VTI", null, 1.0, 100_00L, 1L, null, null)
        val b = repository.addHoldingPurchase(database.insertAccountRow("B"), "VTI", null, 2.0, 200_00L, 1L, null, null)

        assertTrue(a != b)
        assertEquals(1.0, repository.getHoldingById(a)!!.shares, 1e-9)
        assertEquals(2.0, repository.getHoldingById(b)!!.shares, 1e-9)
    }

    @Test
    fun `a purchase stores the lot's date, purpose and notes`() = runTest {
        val id = repository.addHoldingPurchase(database.insertAccountRow(), "VTI", null, 1.0, 100_00L, local(2024, 2, 29), "Roth", "first buy")

        val lot = repository.getLots(id).first().single()

        assertEquals(local(2024, 2, 29), lot.acquiredDate)
        assertEquals("Roth", lot.purpose)
        assertEquals("first buy", lot.notes)
    }

    // --- lots ---

    @Test
    fun `lots are listed oldest first`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L)
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 300L, purpose = "c", shares = 1.0, costBasis = 1L))
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 100L, purpose = "a", shares = 1.0, costBasis = 1L))
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 200L, purpose = "b", shares = 1.0, costBasis = 1L))

        assertEquals(listOf("a", "b", "c"), repository.getLots(id).first().map { it.purpose })
    }

    @Test
    fun `a holding with zero shares and zero cost gets no migrated lot`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L)

        assertEquals(emptyList(), repository.getLots(id).first())
    }

    @Test
    fun `updating a lot recalculates the holding totals`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L)
        val lotA = repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 1L, purpose = null, shares = 2.0, costBasis = 200_00L))
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 2L, purpose = null, shares = 1.0, costBasis = 150_00L))

        repository.updateHoldingLot(HoldingLot(id = lotA, holdingId = id, acquiredDate = 1L, purpose = "fixed", shares = 3.5, costBasis = 333_33L))

        val stored = repository.getHoldingById(id)!!
        assertEquals(4.5, stored.shares, 1e-9)
        assertEquals(483_33L, stored.costBasis)
        assertEquals("fixed", repository.getLots(id).first().first().purpose)
    }

    @Test
    fun `deleting the last lot leaves the holding at zero`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L)
        val lot = repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 1L, purpose = null, shares = 2.0, costBasis = 200_00L))

        repository.deleteHoldingLot(lot)

        val stored = repository.getHoldingById(id)!!
        assertEquals(0.0, stored.shares, 0.0)
        assertEquals(0L, stored.costBasis)
    }

    @Test
    fun `deleting an unknown lot changes nothing`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L)
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 1L, purpose = null, shares = 2.0, costBasis = 200_00L))

        repository.deleteHoldingLot(9_999L)

        assertEquals(200_00L, repository.getHoldingById(id)!!.costBasis)
        assertEquals(1, repository.getLots(id).first().size)
    }

    @Test
    fun `lots of very large positions sum without losing cents`() = runTest {
        val id = holding(database.insertAccountRow(), "BRK.A", shares = 0.0, cost = 0L)
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 1L, purpose = null, shares = 100.0, costBasis = 7_000_000_000_01L))
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 2L, purpose = null, shares = 50.0, costBasis = 3_500_000_000_99L))

        assertEquals(10_500_000_001_00L, repository.getHoldingById(id)!!.costBasis)
    }

    // --- edit / delete holding ---

    @Test
    fun `updating a holding saves its new symbol and name`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", name = "Old")
        val current = repository.getHoldingById(id)!!

        repository.updateHolding(current.copy(name = "Vanguard Total"))

        assertEquals("Vanguard Total", repository.getHoldingById(id)!!.name)
    }

    @Test
    @Ignore("BUG TODO 0.40: saving a holding's name rewrites shares/cost basis from the dialog's stale copy")
    fun `renaming a holding from a stale copy keeps the lot totals`() = runTest {
        val id = holding(database.insertAccountRow(), "VTI", shares = 0.0, cost = 0L)
        val staleCopy = repository.getHoldingById(id)!! // dialog opened before the lot was added
        repository.insertHoldingLot(HoldingLot(holdingId = id, acquiredDate = 1L, purpose = null, shares = 10.0, costBasis = 1_000_00L))

        repository.updateHolding(staleCopy.copy(name = "Renamed"))

        val stored = repository.getHoldingById(id)!!
        assertEquals("Renamed", stored.name)
        assertEquals(10.0, stored.shares, 1e-9)
        assertEquals(1_000_00L, stored.costBasis)
    }

    @Test
    fun `deleting a holding removes its lots, dividends and snapshot rows but not other holdings`() = runTest {
        val account = database.insertAccountRow()
        val doomed = repository.addHoldingPurchase(account, "VTI", null, 1.0, 100_00L, 1L, null, null)
        val kept = repository.addHoldingPurchase(account, "BND", null, 1.0, 100_00L, 1L, null, null)
        transaction(database) {
            DividendEvents.insert {
                it[holdingId] = doomed.toInt(); it[symbol] = "VTI"; it[paymentDate] = 1L
                it[amount] = 5L; it[perShare] = 5L; it[shares] = 1.0
            }
            val snap = PortfolioSnapshots.insertAndGetId {
                it[date] = 1L; it[totalValue] = 0L; it[totalCostBasis] = 0L; it[totalGainLoss] = 0L
            }
            listOf(doomed, kept).forEach { h ->
                HoldingSnapshots.insert {
                    it[portfolioSnapshotId] = snap; it[holdingId] = h.toInt(); it[symbol] = "X"
                    it[shares] = 1.0; it[costBasis] = 1L; it[marketValue] = 1L; it[price] = 1L
                }
            }
        }

        repository.deleteHolding(doomed)

        assertNull(repository.getHoldingById(doomed))
        assertEquals(listOf(kept), repository.getAllHoldings().map { it.id })
        transaction(database) {
            assertEquals(1L, HoldingLots.selectAll().count())
            assertEquals(0L, DividendEvents.selectAll().count())
            assertEquals(1L, HoldingSnapshots.selectAll().count())
            assertEquals(1L, Holdings.selectAll().count())
        }
    }

    // --- prices ---

    @Test
    fun `prices on different days are kept as separate rows stored at local midnight`() = runTest {
        repository.updatePrice("VTI", 100_00L, local(2026, 3, 2, 9, 30))
        repository.updatePrice("VTI", 101_00L, local(2026, 3, 3, 15, 59))

        val history = repository.getPriceHistory("VTI", 10)

        assertEquals(listOf(local(2026, 3, 3), local(2026, 3, 2)), history.map { it.date })
        assertEquals(listOf(101_00L, 100_00L), history.map { it.price })
    }

    @Test
    fun `a later refresh on the same day overwrites that day's price`() = runTest {
        repository.updatePrice("VTI", 100_00L, local(2026, 3, 2, 0, 0))
        repository.updatePrice("VTI", 99_00L, local(2026, 3, 2, 23, 59))

        val history = repository.getPriceHistory("VTI", 10)

        assertEquals(1, history.size)
        assertEquals(99_00L, history.single().price)
        assertEquals(99_00L, repository.getLatestPrice("VTI")!!.price)
    }

    @Test
    fun `price history honours the limit and is per symbol`() = runTest {
        (1..5).forEach { d -> repository.updatePrice("VTI", d * 100L, local(2026, 3, d, 12)) }
        repository.updatePrice("BND", 1L, local(2026, 3, 9, 12))

        val history = repository.getPriceHistory("VTI", 2)

        assertEquals(listOf(500L, 400L), history.map { it.price })
    }

    @Test
    fun `an unknown symbol has no latest price`() = runTest {
        assertNull(repository.getLatestPrice("NOPE"))
    }

    @Test
    fun `prices are stored per day even across a leap day`() = runTest {
        repository.updatePrice("VTI", 1L, local(2028, 2, 28, 12))
        repository.updatePrice("VTI", 2L, local(2028, 2, 29, 12))
        repository.updatePrice("VTI", 3L, local(2028, 3, 1, 12))

        assertEquals(3, transaction(database) { SecurityPrices.selectAll().count() }.toInt())
    }
}
