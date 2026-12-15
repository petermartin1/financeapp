package com.financeapp.data.repository

import com.financeapp.domain.model.AccountType
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TODO 3.6 (IRA part): an investment account can be marked tax-advantaged (IRA/401k). The flag is
 * stored with the account, and the sales and lots the wash-sale replay reads carry it.
 */
class TaxAdvantagedAccountTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var investments: InvestmentRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        val dispatcher = UnconfinedTestDispatcher()
        accounts = AccountRepositoryImpl(database, dispatcher)
        investments = InvestmentRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private fun account(name: String, taxAdvantaged: Boolean) = runBlocking {
        accounts.insertAccount(
            TestDataFactory.createTestAccount(name = name, type = AccountType.INVESTMENT).copy(isTaxAdvantaged = taxAdvantaged)
        )
    }

    @Test
    fun `an account is not tax-advantaged unless marked, and the mark is saved and can be cleared`() = runBlocking {
        val brokerage = account("Brokerage", taxAdvantaged = false)
        val ira = account("IRA", taxAdvantaged = true)
        assertFalse(accounts.getAccountById(brokerage)!!.isTaxAdvantaged)
        assertTrue(accounts.getAccountById(ira)!!.isTaxAdvantaged)

        accounts.updateAccount(accounts.getAccountById(ira)!!.copy(isTaxAdvantaged = false))
        assertFalse(accounts.getAccountById(ira)!!.isTaxAdvantaged)
        accounts.updateAccount(accounts.getAccountById(brokerage)!!.copy(isTaxAdvantaged = true))
        assertTrue(accounts.getAccountById(brokerage)!!.isTaxAdvantaged)
    }

    @Test
    fun `sales and held lots carry their account's tax-advantaged mark`() = runBlocking {
        val brokerage = account("Brokerage", taxAdvantaged = false)
        val ira = account("IRA", taxAdvantaged = true)
        val taxable = investments.addHoldingPurchase(brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2025, 1, 2).toStoredMillis(), null, null)
        val sheltered = investments.addHoldingPurchase(ira, "VTI", null, 10.0, 1_000_00, LocalDate(2025, 1, 2).toStoredMillis(), null, null)
        investments.sellShares(taxable, 1.0, 90_00, LocalDate(2025, 3, 1).toStoredMillis())
        investments.sellShares(sheltered, 1.0, 90_00, LocalDate(2025, 3, 1).toStoredMillis())

        assertEquals(mapOf(brokerage to false, ira to true), investments.getAllSales().associate { it.accountId to it.taxAdvantaged })
        assertEquals(mapOf(brokerage to false, ira to true), investments.getAllHeldLots().associate { it.accountId to it.taxAdvantaged })
    }

    @Test
    fun `a loss bought back in the IRA adds nothing to the IRA holding's basis`() = runBlocking {
        val brokerage = account("Brokerage", taxAdvantaged = false)
        val ira = account("IRA", taxAdvantaged = true)
        val sold = investments.addHoldingPurchase(brokerage, "VTI", null, 10.0, 1_000_00, LocalDate(2025, 1, 2).toStoredMillis(), null, null)
        investments.sellShares(sold, 10.0, 800_00, LocalDate(2025, 3, 1).toStoredMillis())
        investments.addHoldingPurchase(ira, "VTI", null, 10.0, 800_00, LocalDate(2025, 3, 10).toStoredMillis(), null, null)

        assertEquals(emptyMap(), investments.getHoldingWashAdjustments())
        val report = com.financeapp.domain.reporting.buildCapitalGainsReport(
            com.financeapp.domain.model.ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
            investments.getAllSales(), emptyMap(), investments.getAllHeldLots()
        )
        assertEquals(200_00L, report.washSalePermanentlyDisallowed)
    }
}
