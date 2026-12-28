package com.financeapp.data.repository

import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.OtherGains
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Form8949Box
import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.model.InvestmentAction.BUY
import com.financeapp.domain.model.InvestmentAction.RETURN_OF_CAPITAL
import com.financeapp.domain.model.InvestmentAction.SELL
import com.financeapp.domain.model.InvestmentAction.SHARES_IN
import com.financeapp.domain.model.OtherGainKind
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.SnapshotType
import com.financeapp.domain.model.TimeRange
import com.financeapp.domain.reporting.buildCapitalGainsReport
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
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The part of a return of capital above a lot's cost is a capital gain with no shares sold (TODO 3.7). */
@OptIn(ExperimentalCoroutinesApi::class)
class ReturnOfCapitalGainTest {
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

    private fun row(id: String, action: InvestmentAction, date: LocalDate, shares: Double, cents: Long) =
        ImportedInvestmentTransaction(id, date, action, "AAPL", "Apple Inc.", shares, cents)

    private val old = row("B1", BUY, LocalDate(2022, 1, 5), 10.0, 100_00)
    private val recent = row("B2", BUY, LocalDate(2024, 1, 5), 10.0, 30_00)
    private val payment = row("RC", RETURN_OF_CAPITAL, LocalDate(2024, 6, 3), 0.0, 100_00)

    private suspend fun import(vararg rows: ImportedInvestmentTransaction) = repository.importInvestmentTransactions(account, rows.toList())
    private suspend fun gains() = repository.getOtherGains().map { listOf(it.shares, it.proceeds, it.costBasis) }
    private fun costs() = transaction(database) { HoldingLots.selectAll().orderBy(HoldingLots.id).map { it[HoldingLots.costBasis] } }

    @Test
    fun `it starts in the box for no Form 1099-B, and ticking either choice clears the other`() = runTest {
        import(old, recent, payment)
        val id = -repository.getOtherGains().single().id
        suspend fun box() = buildCapitalGainsReport(
            ReportDateRange(LocalDate(2024, 1, 1), LocalDate(2024, 12, 31)), emptyList(), emptyMap(), otherGains = repository.getOtherGains()
        ).years.single().sales.single().box

        assertEquals(Form8949Box.C, box())
        repository.setSaleCovered(id, true)
        assertEquals(Form8949Box.A, box())
        repository.setSaleNoForm1099B(id, true)
        assertEquals(Form8949Box.C, box())
        repository.setSaleNoForm1099B(id, false)
        assertEquals(Form8949Box.B, box())
    }

    @Test
    fun `only the part above a lot's own cost is a gain, with that lot's term`() = runTest {
        assertEquals(emptyList(), import(old, recent, payment).notApplied)

        // $50 to each lot: the old one still has cost, the recent one had only $30.
        assertEquals(listOf(50_00L, 0L), costs())
        assertEquals(50_00L, repository.getAllHoldings().single().costBasis)
        assertEquals(20.0, repository.getAllHoldings().single().shares)
        assertEquals(listOf(listOf(10.0, 20_00L, 0L)), gains())

        import(row("RC2", RETURN_OF_CAPITAL, LocalDate(2024, 7, 3), 0.0, 140_00))
        val report = buildCapitalGainsReport(
            ReportDateRange(LocalDate(2024, 1, 1), LocalDate(2024, 12, 31)), emptyList(), emptyMap(), otherGains = repository.getOtherGains()
        )
        val rows = report.years.single().sales
        assertEquals(
            listOf(GainTerm.SHORT to 20_00L, GainTerm.LONG to 20_00L, GainTerm.SHORT to 70_00L),
            rows.map { it.term to it.gainLoss }
        )
        assertTrue(rows.all { it.kind == OtherGainKind.RETOFCAP && "no shares were sold" in it.notes.single() })
    }

    @Test
    fun `importing again adds nothing, and building the holding again replaces the gain`() = runTest {
        val file = arrayOf(recent, payment)
        import(*file)
        assertEquals(listOf(listOf(10.0, 70_00L, 0L)), gains())
        assertEquals(2, import(*file).duplicates)
        assertEquals(1, gains().size)

        repository.deleteHolding(repository.getAllHoldings().single().id)
        val transactions = TransactionRepositoryImpl(database, UnconfinedTestDispatcher())
        transaction(database) { Transactions.selectAll().map { it[Transactions.id].value.toLong() } }.forEach { transactions.deleteTransaction(it) }
        assertEquals(1, gains().size, "kept, as recorded sales are")

        assertEquals(2, import(recent.copy(amount = 80_00), payment).imported)
        assertEquals(listOf(listOf(10.0, 20_00L, 0L)), gains())
    }

    @Test
    fun `a lot with no cost, which may not be known, is refused`() = runTest {
        val result = import(row("T1", SHARES_IN, LocalDate(2022, 1, 5), 10.0, 0), payment)

        assertTrue("$0" in result.notApplied.single(), result.notApplied.single())
        assertEquals(emptyList(), gains())
        assertEquals(1, transaction(database) { Transactions.selectAll().count() }, "only the transfer's row")
    }

    @Test
    fun `a lot whose cost carries a wash-sale adjustment is refused`() = runTest {
        import(
            row("B1", BUY, LocalDate(2023, 1, 5), 10.0, 1_000_00), row("S1", SELL, LocalDate(2024, 1, 10), 10.0, 900_00),
            row("B2", BUY, LocalDate(2024, 1, 15), 10.0, 30_00)
        )
        val message = import(payment).notApplied.single()

        assertTrue("wash sale" in message, message)
        assertEquals(listOf(30_00L), costs())
        assertEquals(emptyList(), gains())
    }

    @Test
    fun `entering a lot's unknown purchase date corrects its gain too`() = runTest {
        import(recent, payment)
        transaction(database) {
            HoldingLots.update { it[dateUnknown] = true }
            OtherGains.update { it[dateUnknown] = true }
        }
        val lot = repository.getLots(repository.getAllHoldings().single().id).first().single()
        val real = LocalDate(2020, 2, 3).toStoredMillis()

        repository.updateHoldingLot(lot.copy(acquiredDate = real, dateUnknown = false))

        assertEquals(listOf(real to false), repository.getOtherGains().map { it.startDate to it.dateUnknown })
    }

    @Test
    fun `performance counts all of the payment`() = runTest {
        val (client, _) = mockYahooClient { respondJson("{}") }
        val performance = PerformanceRepositoryImpl(database, repository, QuoteRepositoryImpl(client, repository, InMemoryPreferencesStore()))
        import(recent)
        repository.updatePrice("AAPL", 20_00, LocalDate(2024, 6, 1).toStoredMillis())
        performance.createPortfolioSnapshot(SnapshotType.DAILY)
        Thread.sleep(5)
        import(payment)
        repository.updatePrice("AAPL", 10_00, LocalDate(2024, 6, 3).toStoredMillis())
        Thread.sleep(5)
        performance.createPortfolioSnapshot(SnapshotType.DAILY)

        // Worth $200, then $100 plus the $100 paid out.
        assertEquals(0L, performance.calculatePerformanceMetrics(TimeRange.ALL_TIME)!!.totalReturn)
    }
}
