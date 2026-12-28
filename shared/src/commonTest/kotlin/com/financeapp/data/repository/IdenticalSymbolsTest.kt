package com.financeapp.data.repository

import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.reporting.realizedGainsWithWashSales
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
import kotlin.test.assertFailsWith

/** TODO 3.6: declaring symbols substantially identical, over the real repository. */
class IdenticalSymbolsTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private var brokerage = 0L
    private var ira = 0L
    private var voo = 0L

    private fun day(y: Int, m: Int, d: Int) = LocalDate(y, m, d).toStoredMillis()

    @BeforeTest
    fun setup() = runBlocking {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database)
        accounts = AccountRepositoryImpl(database)
        brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        ira = accounts.insertAccount(TestDataFactory.createTestAccount(name = "IRA").copy(isTaxAdvantaged = true))
        voo = repository.addHoldingPurchase(brokerage, "VOO", null, 10.0, 1_000_00, day(2025, 1, 2), null, null)
        repository.sellShares(voo, 10.0, 800_00, day(2025, 3, 3))
        Unit
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    private suspend fun disallowed() =
        realizedGainsWithWashSales(repository.getAllSales(), repository.getAllHeldLots(), emptyMap()).sumOf { it.washSaleDisallowed }

    @Test
    fun `declaring two funds identical adjusts the replacement holding everywhere, and removing it puts it back`() = runBlocking {
        val ivv = repository.addHoldingPurchase(brokerage, "IVV", null, 10.0, 900_00, day(2025, 3, 10), null, null)
        suspend fun portfolioBasis() = repository.getPortfolio().first().single { it.holding.id == ivv }.adjustedCostBasis
        assertEquals(listOf(0L, 900_00L), listOf(disallowed(), portfolioBasis()))
        assertEquals(emptyMap(), repository.getHoldingWashAdjustments())

        repository.addIdenticalSymbolGroup(listOf(" voo", "IVV"))
        assertEquals(listOf(listOf("IVV", "VOO")), repository.getIdenticalSymbolGroups())
        assertEquals(200_00L, disallowed())
        assertEquals(mapOf(ivv to 200_00L), repository.getHoldingWashAdjustments())
        assertEquals(1_100_00L, portfolioBasis())

        repository.removeIdenticalSymbolGroup("VOO")
        assertEquals(emptyList(), repository.getIdenticalSymbolGroups())
        assertEquals(listOf(0L, 900_00L), listOf(disallowed(), portfolioBasis()))
    }

    @Test
    fun `an identical fund bought in an IRA counts, with nothing added to its basis`() = runBlocking {
        repository.addHoldingPurchase(ira, "IVV", null, 5.0, 450_00, day(2025, 3, 10), null, null)
        repository.addIdenticalSymbolGroup(listOf("VOO", "IVV"))
        val row = realizedGainsWithWashSales(repository.getAllSales(), repository.getAllHeldLots(), emptyMap()).single()
        assertEquals(listOf(100_00L, 100_00L), listOf(row.washSaleDisallowed, row.permanentlyDisallowed))
        assertEquals(emptyMap(), repository.getHoldingWashAdjustments())
    }

    @Test
    fun `a split imported later for either fund doesn't change how many shares match`() = runBlocking {
        val ivv = repository.addHoldingPurchase(brokerage, "IVV", null, 10.0, 900_00, day(2025, 3, 10), null, null)
        repository.addHoldingPurchase(ira, "VOO", null, 1.0, 90_00, day(2020, 1, 2), null, null)
        repository.addIdenticalSymbolGroup(listOf("VOO", "IVV"))
        suspend fun split(account: Long, symbol: String, ratio: Double) = repository.importInvestmentTransactions(
            account,
            listOf(
                ImportedInvestmentTransaction(
                    fitId = "S$symbol", date = LocalDate(2025, 9, 2), action = InvestmentAction.SPLIT, symbol = symbol,
                    securityName = null, shares = 0.0, amount = 0, splitRatio = ratio
                )
            )
        ).also { assertEquals(emptyList(), it.notApplied) }
        split(ira, "VOO", 2.0)
        assertEquals(mapOf(ivv to 200_00L), repository.getHoldingWashAdjustments())
        split(brokerage, "IVV", 3.0)
        assertEquals(mapOf(ivv to 200_00L), repository.getHoldingWashAdjustments())
        assertEquals(200_00L, disallowed())
    }

    @Test
    fun `only the symbols of the sale's own group count`() = runBlocking {
        repository.addHoldingPurchase(brokerage, "BND", null, 10.0, 900_00, day(2025, 3, 10), null, null)
        repository.addIdenticalSymbolGroup(listOf("BND", "AGG"))
        repository.addIdenticalSymbolGroup(listOf("SPY", "IVV", "VOO"))
        assertEquals(0L, disallowed())
        assertEquals(listOf(listOf("AGG", "BND"), listOf("IVV", "SPY", "VOO")), repository.getIdenticalSymbolGroups())
    }

    @Test
    fun `a group needs two symbols, each in one group only`() = runBlocking {
        assertFailsWith<IllegalArgumentException> { repository.addIdenticalSymbolGroup(listOf("VOO", "voo ", " ")) }
        repository.addIdenticalSymbolGroup(listOf("VOO", "IVV"))
        val error = assertFailsWith<IllegalArgumentException> { repository.addIdenticalSymbolGroup(listOf("SPY", "IVV")) }
        assertEquals("IVV is already in a group with VOO. Remove that group first.", error.message)
        assertEquals(listOf(listOf("IVV", "VOO")), repository.getIdenticalSymbolGroups())
    }

    @Test
    fun `deleting the holding or its account still works with a group declared`() = runBlocking {
        val ivv = repository.addHoldingPurchase(ira, "IVV", null, 5.0, 450_00, day(2025, 3, 10), null, null)
        repository.addIdenticalSymbolGroup(listOf("VOO", "IVV"))
        repository.deleteHolding(ivv)
        accounts.deleteAccount(brokerage)
        assertEquals(emptyList(), repository.getAllSales())
        assertEquals(listOf(listOf("IVV", "VOO")), repository.getIdenticalSymbolGroups())
    }
}
