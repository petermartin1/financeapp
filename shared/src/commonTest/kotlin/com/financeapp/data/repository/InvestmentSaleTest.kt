package com.financeapp.data.repository

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.HoldingLot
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
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Recording a sale: lots are drawn down FIFO or by a chosen lot, and the realized gain kept (TODO 3.1). */
@OptIn(ExperimentalCoroutinesApi::class)
class InvestmentSaleTest {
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

    /** VTI in a new account: 10 shares for $1,000 (2020-01-15) and 10 shares for $2,000 (2021-06-01). */
    private suspend fun twoLots(): Pair<Long, Long> {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00L, day(2020, 1, 15), "First", null)
        repository.insertHoldingLot(HoldingLot(holdingId = holdingId, acquiredDate = day(2021, 6, 1), purpose = "Second", shares = 10.0, costBasis = 2_000_00L))
        return account to holdingId
    }

    private fun cashRows() = transaction(database) {
        Transactions.selectAll().where { Transactions.transactionType eq "SELL" }.toList()
    }

    @Test
    fun `a FIFO sale takes the oldest lot first and records the gain per lot`() = runTest {
        val (account, holdingId) = twoLots()

        val sales = repository.sellShares(holdingId, 15.0, 3_000_00L, day(2023, 3, 1))

        assertEquals(2, sales.size)
        val (first, second) = sales
        assertEquals(day(2020, 1, 15), first.acquiredDate)
        assertEquals(10.0, first.shares)
        assertEquals(1_000_00L, first.costBasis)
        assertEquals(2_000_00L, first.proceeds)
        assertEquals(1_000_00L, first.gainLoss)
        assertEquals(day(2021, 6, 1), second.acquiredDate)
        assertEquals(5.0, second.shares)
        assertEquals(1_000_00L, second.costBasis)
        assertEquals(1_000_00L, second.proceeds)
        sales.forEach {
            assertEquals(account, it.accountId)
            assertEquals("VTI", it.symbol)
            assertEquals(day(2023, 3, 1), it.saleDate)
        }

        val lots = repository.getLots(holdingId).first()
        assertEquals(1, lots.size, "the first lot is used up and removed")
        assertEquals(5.0, lots.single().shares)
        assertEquals(1_000_00L, lots.single().costBasis)
        val holding = repository.getHoldingById(holdingId)!!
        assertEquals(5.0, holding.shares)
        assertEquals(1_000_00L, holding.costBasis)
        assertEquals(sales, repository.getSales(holdingId).first().sortedBy { it.acquiredDate })
    }

    @Test
    fun `a sale of a chosen lot leaves the other lots alone`() = runTest {
        val (_, holdingId) = twoLots()
        val second = repository.getLots(holdingId).first().single { it.purpose == "Second" }

        val sale = repository.sellShares(holdingId, 5.0, 900_00L, day(2023, 3, 1), lotId = second.id).single()

        assertEquals(1_000_00L, sale.costBasis)
        assertEquals(-100_00L, sale.gainLoss)
        assertEquals("Second", sale.lotPurpose)
        val lots = repository.getLots(holdingId).first().associateBy { it.purpose }
        assertEquals(10.0, lots.getValue("First").shares)
        assertEquals(5.0, lots.getValue("Second").shares)
        assertEquals(1_000_00L, lots.getValue("Second").costBasis)
    }

    @Test
    fun `depositing the proceeds credits the account's cash with a Sell transaction`() = runTest {
        val (account, holdingId) = twoLots()

        repository.sellShares(holdingId, 15.0, 3_000_00L, day(2023, 3, 1), depositToCash = true)

        val credit = cashRows().single()
        assertEquals(account.toInt(), credit[Transactions.accountId].value)
        assertEquals(3_000_00L, credit[Transactions.amount])
        assertEquals(day(2023, 3, 1), credit[Transactions.date])
        assertEquals("Sell VTI", credit[Transactions.memo])
        val categoryType = transaction(database) {
            Categories.selectAll().where { Categories.id eq credit[Transactions.categoryId]!! }.single()[Categories.type]
        }
        assertEquals("TRANSFER", categoryType, "a sale is neither income nor expense")
        assertEquals(1, cashChanges)
    }

    @Test
    fun `without depositing the proceeds no cash transaction is written`() = runTest {
        val (_, holdingId) = twoLots()

        repository.sellShares(holdingId, 1.0, 150_00L, day(2023, 3, 1), depositToCash = false)

        assertTrue(cashRows().isEmpty())
        assertEquals(0, cashChanges)
    }

    @Test
    fun `selling more shares than are held fails and changes nothing`() = runTest {
        val (_, holdingId) = twoLots()

        assertFailsWith<IllegalArgumentException> {
            repository.sellShares(holdingId, 20.5, 3_000_00L, day(2023, 3, 1), depositToCash = true)
        }

        assertEquals(20.0, repository.getHoldingById(holdingId)!!.shares)
        assertEquals(2, repository.getLots(holdingId).first().size)
        assertTrue(repository.getSales(holdingId).first().isEmpty())
        assertTrue(cashRows().isEmpty())
    }

    @Test
    fun `a FIFO sale only uses lots bought on or before the sale date`() = runTest {
        val (_, holdingId) = twoLots()

        val error = assertFailsWith<IllegalArgumentException> {
            repository.sellShares(holdingId, 15.0, 3_000_00L, day(2020, 12, 31))
        }
        assertTrue(error.message!!.contains("10"), error.message)

        val sale = repository.sellShares(holdingId, 10.0, 1_500_00L, day(2020, 12, 31)).single()
        assertEquals(day(2020, 1, 15), sale.acquiredDate)
    }

    @Test
    fun `a chosen lot bought after the sale date is refused`() = runTest {
        val (_, holdingId) = twoLots()
        val second = repository.getLots(holdingId).first().single { it.purpose == "Second" }

        assertFailsWith<IllegalArgumentException> {
            repository.sellShares(holdingId, 1.0, 100_00L, day(2021, 5, 31), lotId = second.id)
        }
    }

    @Test
    fun `partial sales split cost to the cent and the last sale takes what is left`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "ABC", null, 3.0, 100_00L, day(2022, 1, 1), null, null)

        val first = repository.sellShares(holdingId, 1.0, 10_00L, day(2022, 6, 1)).single()
        val rest = repository.sellShares(holdingId, 2.0, 20_00L, day(2022, 7, 1)).single()

        assertEquals(33_33L, first.costBasis)
        assertEquals(66_67L, rest.costBasis)
        assertTrue(repository.getLots(holdingId).first().isEmpty())
        val holding = repository.getHoldingById(holdingId)!!
        assertEquals(0.0, holding.shares)
        assertEquals(0L, holding.costBasis)
    }

    @Test
    fun `proceeds split across lots add up to the exact total`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "ABC", null, 1.0, 10_00L, day(2022, 1, 1), null, null)
        repository.insertHoldingLot(HoldingLot(holdingId = holdingId, acquiredDate = day(2022, 2, 1), purpose = null, shares = 1.0, costBasis = 10_00L))
        repository.insertHoldingLot(HoldingLot(holdingId = holdingId, acquiredDate = day(2022, 3, 1), purpose = null, shares = 1.0, costBasis = 10_00L))

        val sales = repository.sellShares(holdingId, 3.0, 100_00L, day(2022, 6, 1))

        assertEquals(listOf(33_33L, 33_33L, 33_34L), sales.map { it.proceeds })
    }

    @Test
    fun `realized sales outlive deleting the holding but go with the account`() = runTest {
        val (account, holdingId) = twoLots()
        repository.sellShares(holdingId, 20.0, 5_000_00L, day(2023, 3, 1), depositToCash = true)

        repository.deleteHolding(holdingId)
        assertEquals(2, repository.getAllSales().size)

        AccountRepositoryImpl(database).deleteAccount(account)
        assertEquals(0L, transaction(database) { LotSales.selectAll().count() })
    }

    @Test
    fun `selling zero or negative shares is refused`() = runTest {
        val (_, holdingId) = twoLots()
        assertFailsWith<IllegalArgumentException> { repository.sellShares(holdingId, 0.0, 0L, day(2023, 3, 1)) }
        assertFailsWith<IllegalArgumentException> { repository.sellShares(holdingId, 1.0, -1L, day(2023, 3, 1)) }
    }
}
