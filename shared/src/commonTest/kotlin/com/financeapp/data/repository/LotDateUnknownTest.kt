package com.financeapp.data.repository

import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.Holding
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
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TODO 0.44b: a lot made from a holding recorded before lots existed has no real purchase date.
 * It is flagged "purchase date unknown" until the user enters the date, and the flag travels with
 * sales drawn from it so the capital-gains report can warn about their term.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LotDateUnknownTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private fun day(y: Int, m: Int, d: Int) = LocalDate(y, m, d).toStoredMillis()

    private suspend fun legacyHolding(account: Long, symbol: String = "VTI", shares: Double = 10.0, cost: Long = 1_000_00L): Long =
        repository.insertHolding(Holding(accountId = account, symbol = symbol, name = null, shares = shares, costBasis = cost))

    @Test
    fun `converting a legacy holding makes a lot flagged purchase date unknown`() = runTest {
        val holdingId = legacyHolding(database.insertAccountRow())

        val lot = repository.getLots(holdingId).first().single()

        assertTrue(lot.dateUnknown)
        assertEquals("Migrated lot", lot.purpose)
        assertEquals(10.0, lot.shares, 1e-9)
        assertEquals(1_000_00L, lot.costBasis)
    }

    @Test
    fun `lots bought normally have a known purchase date`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 5.0, 500_00L, day(2024, 1, 2), null, null)
        repository.insertHoldingLot(HoldingLot(holdingId = holdingId, acquiredDate = day(2024, 2, 1), purpose = null, shares = 1.0, costBasis = 100_00L))

        assertTrue(repository.getLots(holdingId).first().none { it.dateUnknown })
        assertTrue(repository.getAllHeldLots().none { it.dateUnknown })
    }

    @Test
    fun `a purchase added to a legacy holding flags only the converted lot`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = legacyHolding(account)
        repository.addHoldingPurchase(account, "VTI", null, 2.0, 300_00L, day(2025, 5, 1), "New", null)

        val lots = repository.getLots(holdingId).first()
        assertEquals(listOf(true), lots.filter { it.purpose == "Migrated lot" }.map { it.dateUnknown })
        assertEquals(listOf(false), lots.filter { it.purpose == "New" }.map { it.dateUnknown })
    }

    @Test
    fun `held lots carry the flag for wash-sale matching`() = runTest {
        val holdingId = legacyHolding(database.insertAccountRow())
        repository.getLots(holdingId).first()

        assertEquals(listOf(true), repository.getAllHeldLots().map { it.dateUnknown })
    }

    @Test
    fun `saving the lot with dateUnknown off clears the flag and keeps the entered date`() = runTest {
        val holdingId = legacyHolding(database.insertAccountRow())
        val lot = repository.getLots(holdingId).first().single()

        repository.updateHoldingLot(lot.copy(acquiredDate = day(2015, 3, 9), dateUnknown = false))

        val saved = repository.getLots(holdingId).first().single()
        assertFalse(saved.dateUnknown)
        assertEquals(day(2015, 3, 9), saved.acquiredDate)
    }

    @Test
    fun `a sale from an unknown-date lot is recorded as unknown, one from a known lot is not`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = legacyHolding(account, shares = 10.0, cost = 1_000_00L)
        val unknownLot = repository.getLots(holdingId).first().single()
        // Give the placeholder an early date so a FIFO sale takes it first.
        repository.updateHoldingLot(unknownLot.copy(acquiredDate = day(2020, 1, 1)))
        repository.insertHoldingLot(HoldingLot(holdingId = holdingId, acquiredDate = day(2021, 1, 1), purpose = "Known", shares = 10.0, costBasis = 2_000_00L))

        val rows = repository.sellShares(holdingId, 15.0, 3_000_00L, day(2023, 3, 1))

        assertEquals(listOf(true, false), rows.map { it.dateUnknown })
        assertEquals(listOf(true, false), repository.getAllSales().map { it.dateUnknown })
        assertEquals(listOf(true, false), repository.getSales(holdingId).first().sortedBy { it.id }.map { it.dateUnknown })
    }

    @Test
    fun `entering the real date fixes sales already drawn from that lot`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = legacyHolding(account, shares = 10.0, cost = 1_000_00L)
        val lot = repository.getLots(holdingId).first().single()
        repository.updateHoldingLot(lot.copy(acquiredDate = day(2020, 1, 1)))
        val sale = repository.sellShares(holdingId, 4.0, 600_00L, day(2023, 3, 1)).single()
        assertTrue(sale.dateUnknown)

        val remaining = repository.getLots(holdingId).first().single()
        repository.updateHoldingLot(remaining.copy(acquiredDate = day(2015, 6, 30), dateUnknown = false))

        val fixed = repository.getAllSales().single()
        assertFalse(fixed.dateUnknown)
        assertEquals(day(2015, 6, 30), fixed.acquiredDate)
    }

    @Test
    fun `a real date after an earlier sale leaves that sale flagged and its date alone`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = legacyHolding(account, shares = 10.0, cost = 1_000_00L)
        val lot = repository.getLots(holdingId).first().single()
        repository.updateHoldingLot(lot.copy(acquiredDate = day(2020, 1, 1)))
        repository.sellShares(holdingId, 4.0, 600_00L, day(2023, 3, 1))

        val remaining = repository.getLots(holdingId).first().single()
        repository.updateHoldingLot(remaining.copy(acquiredDate = day(2023, 6, 1), dateUnknown = false))

        val sale = repository.getAllSales().single()
        assertTrue(sale.dateUnknown, "the sale can't have come from shares bought after it")
        assertEquals(day(2020, 1, 1), sale.acquiredDate)
    }

    @Test
    fun `editing a lot with a known date never touches its sales`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = repository.addHoldingPurchase(account, "VTI", null, 10.0, 1_000_00L, day(2020, 1, 1), null, null)
        repository.sellShares(holdingId, 4.0, 600_00L, day(2023, 3, 1))
        val remaining = repository.getLots(holdingId).first().single()

        repository.updateHoldingLot(remaining.copy(acquiredDate = day(2019, 1, 1)))

        assertEquals(day(2020, 1, 1), repository.getAllSales().single().acquiredDate)
    }

    @Test
    fun `undoing a sale that used up an unknown-date lot puts it back still flagged`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = legacyHolding(account, shares = 10.0, cost = 1_000_00L)
        val lot = repository.getLots(holdingId).first().single()
        repository.updateHoldingLot(lot.copy(acquiredDate = day(2020, 1, 1)))
        val sale = repository.sellShares(holdingId, 10.0, 1_500_00L, day(2023, 3, 1)).single()
        assertTrue(repository.getLots(holdingId).first().isEmpty())

        repository.undoSale(sale.id)

        val restored = repository.getLots(holdingId).first().single()
        assertTrue(restored.dateUnknown)
        assertEquals(10.0, restored.shares, 1e-9)
    }

    @Test
    fun `the portfolio calls out holdings with an unknown-date lot, including ones not yet converted`() = runTest {
        val account = database.insertAccountRow()
        val converted = legacyHolding(account, symbol = "OLD")
        repository.getLots(converted).first()
        val notYetConverted = legacyHolding(account, symbol = "OLDER")
        val known = repository.addHoldingPurchase(account, "NEW", null, 1.0, 100_00L, day(2024, 1, 2), null, null)

        val byId = repository.getPortfolio().first().associateBy { it.holding.id }

        assertTrue(byId.getValue(converted).hasUnknownLotDate)
        assertTrue(byId.getValue(notYetConverted).hasUnknownLotDate)
        assertFalse(byId.getValue(known).hasUnknownLotDate)
    }

    @Test
    fun `fixing the last unknown-date lot clears the holding's call-out`() = runTest {
        val holdingId = legacyHolding(database.insertAccountRow())
        val lot = repository.getLots(holdingId).first().single()

        repository.updateHoldingLot(lot.copy(acquiredDate = day(2015, 3, 9), dateUnknown = false))

        assertFalse(repository.getPortfolio().first().single().hasUnknownLotDate)
    }

    // --- An unknown date is a placeholder: the shares count as held on any date ---

    @Test
    fun `shares with an unknown purchase date can be sold on a past date`() = runTest {
        val holdingId = legacyHolding(database.insertAccountRow())

        val sale = repository.sellShares(holdingId, 4.0, 600_00L, day(2023, 3, 1)).single()

        assertTrue(sale.dateUnknown)
        assertEquals(6.0, repository.getHoldingById(holdingId)!!.shares, 1e-9)
    }

    @Test
    fun `the chosen unknown-date lot can be sold on a past date`() = runTest {
        val holdingId = legacyHolding(database.insertAccountRow())
        val lot = repository.getLots(holdingId).first().single()

        assertEquals(4.0, repository.sellShares(holdingId, 4.0, 600_00L, day(2023, 3, 1), lot.id).single().shares, 1e-9)
    }

    @Test
    fun `imported past activity applies to shares with an unknown purchase date`() = runTest {
        val account = database.insertAccountRow()
        val holdingId = legacyHolding(account)
        fun row(id: String, action: InvestmentAction, d: Int, shares: Double = 0.0, amount: Long = 0L, ratio: Double? = null) =
            ImportedInvestmentTransaction(id, LocalDate(2024, 3, d), action, "VTI", null, shares, amount, splitRatio = ratio)

        val result = repository.importInvestmentTransactions(account, listOf(
            row("SP", InvestmentAction.SPLIT, 1, ratio = 2.0),
            row("RC", InvestmentAction.RETURN_OF_CAPITAL, 2, amount = 100_00L),
            row("S", InvestmentAction.SELL, 3, shares = 5.0, amount = 500_00L),
            row("O", InvestmentAction.SHARES_OUT, 4, shares = 5.0)
        ))

        assertEquals(emptyList(), result.notApplied)
        val holding = repository.getHoldingById(holdingId)!!
        assertEquals(10.0, holding.shares, 1e-9)
        assertEquals(450_00L, holding.costBasis) // half of $1,000 less the $100 returned
    }
}
