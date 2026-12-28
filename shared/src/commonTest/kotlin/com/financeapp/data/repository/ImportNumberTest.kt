package com.financeapp.data.repository

import com.financeapp.data.fileimport.OfxParser
import com.financeapp.data.fileimport.QifParser
import com.financeapp.db.schema.AppliedShareEvents
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.test.InvestmentOfxSamples
import com.financeapp.test.InvestmentOfxSamples.AAPL
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Share counts and split ratios in brokerage files that aren't usable numbers: NaN, Infinity or absurdly large. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportNumberTest {
    private lateinit var database: Database
    private lateinit var repository: InvestmentRepositoryImpl
    private var account = 0L

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        account = database.insertAccountRow()
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private val unusable = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e300)

    private fun row(id: String, action: InvestmentAction, day: Int, shares: Double, ratio: Double? = null, symbol: String = "AAPL") =
        ImportedInvestmentTransaction(id, LocalDate(2024, 1, day), action, symbol, null, shares, if (ratio == null) 100_00 else 0, splitRatio = ratio)

    private fun stored() = transaction(database) {
        listOf(HoldingLots, LotSales, AppliedShareEvents, Transactions).map { t -> t.selectAll().map { r -> t.columns.map { r[it].toString() } } }
    }

    private suspend fun refusedAlone(action: InvestmentAction, shares: Double) {
        database.clearAllTables()
        account = database.insertAccountRow()
        repository.importInvestmentTransactions(account, listOf(row("B", InvestmentAction.BUY, 2, 10.0)))
        val before = stored()

        val result = runCatching { repository.importInvestmentTransactions(account, listOf(row("X", action, 5, shares))) }

        assertEquals(1, result.getOrNull()?.notApplied?.size, "$action of $shares is refused and listed: $result")
        assertEquals(before, stored(), "$action of $shares writes nothing")
        val after = repository.importInvestmentTransactions(account, listOf(row("X", action, 5, shares), row("OK", InvestmentAction.BUY, 6, 1.0)))
        assertEquals(1 to 1, after.imported to after.notApplied.size, "the rest of the file imports")
    }

    @Test fun `a buy of an unusable share count is refused`() = runTest { unusable.forEach { refusedAlone(InvestmentAction.BUY, it) } }
    @Test fun `a sale of an unusable share count is refused`() = runTest { unusable.forEach { refusedAlone(InvestmentAction.SELL, it) } }
    @Test fun `a reinvestment of an unusable share count is refused`() = runTest { unusable.forEach { refusedAlone(InvestmentAction.REINVEST, it) } }
    @Test fun `shares in of an unusable count are refused`() = runTest { unusable.forEach { refusedAlone(InvestmentAction.SHARES_IN, it) } }
    @Test fun `shares out of an unusable count are refused`() = runTest { unusable.forEach { refusedAlone(InvestmentAction.SHARES_OUT, it) } }
    @Test fun `a short sale of an unusable share count is refused`() = runTest { unusable.forEach { refusedAlone(InvestmentAction.SELL_SHORT, it) } }

    @Test
    fun `a cover of an unusable share count is refused`() = runTest {
        repository.importInvestmentTransactions(account, listOf(row("S", InvestmentAction.SELL_SHORT, 2, 10.0)))
        for (shares in unusable) {
            assertEquals(1, repository.importInvestmentTransactions(account, listOf(row("X", InvestmentAction.BUY_TO_COVER, 5, shares))).notApplied.size)
        }
        assertEquals(10.0, repository.getShortPositions().first().single().shares)
        assertEquals(emptyList(), repository.getOtherGains())
    }

    @Test
    fun `a split whose ratio or resulting share count is unusable is refused`() = runTest {
        repository.importInvestmentTransactions(account, listOf(row("B", InvestmentAction.BUY, 2, 1e10)))
        val before = stored()
        for (ratio in listOf(Double.NaN, Double.POSITIVE_INFINITY, 1e300, 1e6, 1e-320)) {
            val result = repository.importInvestmentTransactions(account, listOf(row("SP$ratio", InvestmentAction.SPLIT, 5, 0.0, ratio)))
            assertEquals(1, result.notApplied.size, "ratio $ratio")
            assertEquals(before, stored(), "ratio $ratio writes nothing")
        }
    }

    @Test
    fun `a buy from before a split is refused when its count after the split is unusable`() = runTest {
        repository.importInvestmentTransactions(account, listOf(row("B", InvestmentAction.BUY, 2, 1.0), row("SP", InvestmentAction.SPLIT, 5, 0.0, 1000.0)))
        val before = stored()

        val result = repository.importInvestmentTransactions(account, listOf(row("X", InvestmentAction.BUY, 3, 9e14)))

        assertEquals(1, result.notApplied.size)
        assertEquals(before, stored())
    }

    @Test
    fun `an OFX file's unusable share counts and split ratios are skipped and the rest is read`() {
        for (units in listOf("NaN", "Infinity", "-Infinity", "1E300", "0x1p3", "10d")) {
            val s = OfxParser().parseInvestmentStatements(
                InvestmentOfxSamples.statement(
                    InvestmentOfxSamples.buy("B1", "20240210", AAPL, units, "1.00", "-100.00") +
                        InvestmentOfxSamples.sell("S1", "20240211", AAPL, units, "1.00", "100.00") +
                        InvestmentOfxSamples.reinvest("R1", "20240212", AAPL, units, "1.00", "-100.00") +
                        InvestmentOfxSamples.buy("OK", "20240213", AAPL, "2.5", "1.00", "-100.00")
                )
            ).getOrThrow().single()
            assertEquals(listOf("OK" to 2.5), s.transactions.map { it.fitId to it.shares }, units)
            assertEquals(3, s.skippedTransactions, units)
        }
    }

    @Test
    fun `a QIF file's unusable quantities are skipped and the rest is read`() {
        for (quantity in listOf("NaN", "Infinity", "1E300")) {
            val content = "!Account\nNBrokerage\nTInvst\n^\n!Type:Invst\n" +
                listOf("NBuy\nYAAPL\nQ$quantity\nT100.00", "NShrsIn\nYAAPL\nQ$quantity\nT100.00", "NStkSplit\nYAAPL\nQ$quantity", "NBuy\nYAAPL\nQ2\nT100.00")
                    .joinToString("") { "D04/08'24\n$it\n^\n" }
            val rows = parseQif(content)
            assertEquals(listOf(2.0), rows.map { it.shares }, quantity)
            assertTrue(rows.all { it.action == InvestmentAction.BUY })
        }
    }

    @Test
    fun `an OFX split of unusable figures is skipped, and a transfer of them too`() {
        for (figure in listOf("NaN", "Infinity", "1E300")) {
            val s = OfxParser().parseInvestmentStatements(
                InvestmentOfxSamples.statement(
                    InvestmentOfxSamples.split("SP", "20240210", AAPL, oldUnits = "1", newUnits = figure) +
                        InvestmentOfxSamples.transfer("T", "20240211", AAPL, figure, "IN", avgCostBasis = "1.00") +
                        InvestmentOfxSamples.transfer("U", "20240211", AAPL, "1", "IN", avgCostBasis = figure)
                )
            ).getOrThrow().single()
            assertEquals(emptyList(), s.transactions, figure)
            assertEquals(3, s.skippedTransactions, figure)
        }
    }

    @Test
    fun `ordinary ways of writing a share count are still read`() {
        assertEquals(
            listOf(10.0, -4.0, 0.5, 2.0, 0.000123, 3.0),
            listOf("10", "-4", ".5", "2.", "1.23E-4", " +3.0 ").map { com.financeapp.data.fileimport.AmountParser.parseShares(it) }
        )
    }

    private fun parseQif(content: String) = QifParser().parseSections(content).getOrThrow().single().investmentTransactions
}
