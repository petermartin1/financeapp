package com.financeapp.data.repository

import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TODO 3.6: "basis reported to the IRS" set on a lot, which sales from it start with. */
class LotCoveredFlagTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private var account = 0L
    private var holding = 0L

    private fun day(y: Int, m: Int, d: Int) = LocalDate(y, m, d).toStoredMillis()

    @BeforeTest
    fun setup() = runBlocking {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database)
        account = AccountRepositoryImpl(database).insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        holding = repository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00, day(2020, 1, 15), null, null)
        repository.addHoldingPurchase(account, "VTI", null, 10.0, 2_000_00, day(2022, 1, 15), null, null)
        Unit
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    private suspend fun lots(): List<HoldingLot> = repository.getLots(holding).first()
    private suspend fun sell(shares: Double, on: Long = day(2024, 5, 1), lotId: Long? = null) =
        repository.sellShares(holding, shares, (shares * 300_00).toLong(), on, lotId)
    private suspend fun covered() = repository.getAllSales().map { it.covered }

    @Test
    fun `a sale from a lot with nothing set starts as not reported`() = runBlocking {
        assertEquals(listOf(false, false), lots().map { it.covered })
        assertEquals(listOf(false), sell(4.0).map { it.covered })
        assertEquals(listOf(false), covered())
    }

    @Test
    fun `a sale over several lots starts each row with its own lot's flag`() = runBlocking {
        repository.setLotCovered(lots()[1].id, true)
        assertEquals(listOf(false, true), sell(15.0).map { it.covered })
        assertEquals(listOf(false, true), covered())
        assertEquals(listOf(true), lots().map { it.covered }, "the rest of the second lot keeps its flag")
    }

    @Test
    fun `changing the lot's flag leaves sales already recorded alone`() = runBlocking {
        sell(4.0)
        repository.setLotCovered(lots()[0].id, true)
        assertEquals(listOf(false), covered())
        sell(1.0, on = day(2024, 6, 1))
        assertEquals(listOf(false, true), covered())
    }

    @Test
    fun `undoing a sale that used up the lot restores the lot's flag, not the sale's override`() = runBlocking {
        repository.setLotCovered(lots()[0].id, true)
        val sale = sell(10.0).single()
        repository.setSaleCovered(sale.id, false)
        assertEquals(listOf(false), covered())
        repository.undoSale(sale.id)
        assertEquals(listOf(true, false), lots().map { it.covered })

        val other = sell(10.0, lotId = lots()[1].id).single()
        repository.setSaleCovered(other.id, true)
        repository.undoSale(other.id)
        assertEquals(listOf(true, false), lots().map { it.covered })
    }

    @Test
    fun `undoing a sale that left some of the lot keeps the lot's current flag`() = runBlocking {
        val sale = sell(4.0).single()
        repository.setLotCovered(lots()[0].id, true)
        repository.undoSale(sale.id)
        assertEquals(listOf(true, false), lots().map { it.covered })
        assertEquals(10.0, lots()[0].shares)
    }

    @Test
    fun `undoing an earlier sale of a used-up lot restores the flag the lot ended with`() = runBlocking {
        val first = sell(4.0).single()
        repository.setLotCovered(lots()[0].id, true)
        val last = sell(6.0, on = day(2024, 6, 1)).single()
        repository.undoSale(first.id)
        assertEquals(listOf(4.0 to true, 10.0 to false), lots().map { it.shares to it.covered })
        repository.undoSale(last.id)
        assertEquals(listOf(10.0 to true, 10.0 to false), lots().map { it.shares to it.covered })
    }

    @Test
    fun `a split keeps each lot's flag, and its cash in lieu starts with the flag of the lot it came from`() = runBlocking {
        repository.setLotCovered(lots()[0].id, true)
        val result = repository.importInvestmentTransactions(
            account,
            listOf(
                ImportedInvestmentTransaction(
                    fitId = "S1", date = LocalDate(2023, 1, 3), action = InvestmentAction.SPLIT, symbol = "VTI", securityName = null,
                    shares = 30.0, amount = 50_00, splitRatio = 1.525
                )
            )
        )
        assertEquals(emptyList(), result.notApplied)
        assertEquals(listOf(true, false), lots().map { it.covered })
        assertEquals(listOf(true), covered())
    }

    @Test
    fun `shares transferred in start with nothing set`() = runBlocking {
        lots().forEach { repository.setLotCovered(it.id, true) }
        repository.importInvestmentTransactions(
            account,
            listOf(
                ImportedInvestmentTransaction(
                    fitId = "T1", date = LocalDate(2023, 1, 3), action = InvestmentAction.SHARES_IN, symbol = "VTI", securityName = null,
                    shares = 5.0, amount = 900_00
                )
            )
        )
        assertEquals(listOf(true, true, false), lots().map { it.covered })
    }

    @Test
    fun `setting the flag doesn't confirm an unknown purchase date, and editing the lot keeps the flag`() = runBlocking {
        val legacy = repository.insertHolding(
            com.financeapp.domain.model.Holding(accountId = account, symbol = "OLD", name = null, shares = 3.0, costBasis = 300_00)
        )
        val before = repository.getLots(legacy).first().single()
        repository.setLotCovered(before.id, true)
        val after = repository.getLots(legacy).first().single()
        assertTrue(after.covered && after.dateUnknown)
        // A copy read before the flag was set.
        repository.updateHoldingLot(before.copy(shares = 4.0))
        assertEquals(4.0 to true, repository.getLots(legacy).first().single().let { it.shares to it.covered })
    }

    @Test
    fun `a sale is either reported or has no 1099-B, never both, and changing one row leaves the others alone`() = runBlocking {
        repository.setLotCovered(lots()[0].id, true)
        val (first, second) = sell(15.0)
        suspend fun flags() = repository.getAllSales().map { it.covered to it.noForm1099B }
        assertEquals(listOf(true to false, false to false), flags())

        repository.setSaleNoForm1099B(first.id, true)
        assertEquals(listOf(false to true, false to false), flags())
        repository.setSaleCovered(first.id, false)
        assertEquals(listOf(false to true, false to false), flags(), "unticking what wasn't ticked keeps the other mark")
        repository.setSaleCovered(first.id, true)
        assertEquals(listOf(true to false, false to false), flags())
        repository.setSaleNoForm1099B(first.id, false)
        assertEquals(listOf(true to false, false to false), flags())

        repository.setSaleNoForm1099B(second.id, true)
        repository.setSaleNoForm1099B(second.id, false)
        assertEquals(listOf(true to false, false to false), flags())
    }

    @Test
    fun `a lot can be added with the flag set`() = runBlocking {
        repository.insertHoldingLot(
            HoldingLot(holdingId = holding, acquiredDate = day(2023, 1, 15), purpose = null, shares = 1.0, costBasis = 100_00, covered = true)
        )
        assertEquals(listOf(false, false, true), lots().map { it.covered })
    }
}
