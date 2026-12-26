package com.financeapp.data.repository

import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.reporting.heldLotWashAdjustments
import com.financeapp.domain.reporting.realizedGainsWithWashSales
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Wash sales of a stock that has since split: sales before the split are in pre-split shares. */
@OptIn(ExperimentalCoroutinesApi::class)
class WashSaleSplitTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private var nextId = 0

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private fun row(action: InvestmentAction, date: LocalDate, shares: Double, amount: Long = 0L, ratio: Double? = null) =
        ImportedInvestmentTransaction("F${nextId++}", date, action, "VTI", null, shares, amount, splitRatio = ratio)

    /** 200 bought for $20,000; 100 sold at a $2,000 loss, 100 bought back, 100 more sold at a $2,000 loss. */
    private val history = listOf(
        row(InvestmentAction.BUY, LocalDate(2025, 1, 2), 200.0, 20_000_00L),
        row(InvestmentAction.SELL, LocalDate(2025, 3, 1), 100.0, 8_000_00L),
        row(InvestmentAction.BUY, LocalDate(2025, 3, 8), 100.0, 8_000_00L),
        row(InvestmentAction.SELL, LocalDate(2025, 3, 20), 100.0, 8_000_00L)
    )

    private fun split(ratio: Double) = row(InvestmentAction.SPLIT, LocalDate(2025, 6, 2), 0.0, ratio = ratio)

    private suspend fun gains() = realizedGainsWithWashSales(repository.getAllSales(), repository.getAllHeldLots(), emptyMap())

    private suspend fun checkAfter(ratio: Double) {
        val account = database.insertAccountRow()
        assertEquals(emptyList(), repository.importInvestmentTransactions(account, history).notApplied)
        val before = gains().map { it.washSaleDisallowed }
        assertEquals(listOf(2_000_00L, 0L), before)

        assertEquals(emptyList(), repository.importInvestmentTransactions(account, listOf(split(ratio))).notApplied)

        val rows = gains()
        assertEquals(before, rows.map { it.washSaleDisallowed }, "each replacement share absorbs one loss, split or not")
        assertEquals(listOf(100.0, 100.0), rows.map { it.shares }, "the report shows the shares as sold")
        assertEquals(100.0, rows.first().washReplacements.single().shares, 1e-9)
        val adjustment = heldLotWashAdjustments(repository.getAllSales(), repository.getAllHeldLots()).values.single()
        assertEquals(100.0 * ratio, adjustment.shares, 1e-9, "every held share carries the loss")
        assertEquals(2_000_00L, adjustment.adjustment)
    }

    @Test
    fun `a split after a wash sale leaves the disallowed loss as it was`() = runTest { checkAfter(2.0) }

    @Test
    fun `so does a reverse split`() = runTest { checkAfter(0.25) }

    @Test
    fun `a split imported into two accounts counts once, and reaches sales in an account that held none`() = runTest {
        val seller = database.insertAccountRow("Seller")
        val buyers = listOf(database.insertAccountRow("B1"), database.insertAccountRow("B2"))
        repository.importInvestmentTransactions(seller, listOf(
            row(InvestmentAction.BUY, LocalDate(2025, 1, 2), 100.0, 10_000_00L),
            row(InvestmentAction.SELL, LocalDate(2025, 3, 1), 100.0, 8_000_00L)
        ))
        for (buyer in buyers) {
            repository.importInvestmentTransactions(buyer, listOf(row(InvestmentAction.BUY, LocalDate(2025, 3, 8), 50.0, 4_000_00L), split(2.0)))
        }

        val adjustments = heldLotWashAdjustments(repository.getAllSales(), repository.getAllHeldLots())
        assertEquals(listOf(100.0, 100.0), adjustments.values.map { it.shares })
        assertEquals(2_000_00L, adjustments.values.sumOf { it.adjustment })
    }
}
