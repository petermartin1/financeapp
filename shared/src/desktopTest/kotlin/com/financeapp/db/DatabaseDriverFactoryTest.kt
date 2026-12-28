package com.financeapp.db

import com.financeapp.security.FakeSecretService
import com.financeapp.security.FakeRunner
import com.financeapp.security.BankLoginCleanup
import com.financeapp.db.schema.Accounts
import com.financeapp.test.respondJson
import com.financeapp.db.schema.AlertThresholds
import com.financeapp.db.schema.AnnualBudgets
import com.financeapp.db.schema.HiddenAlerts
import com.financeapp.db.schema.Budgets
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.LoanRateChanges
import com.financeapp.db.schema.LoanTermsTable
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.SavingsGoals
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.db.schema.Transactions
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.Base64
import java.util.Properties
import kotlin.test.*

/** The real encrypted H2 database, in a temp directory. */
class DatabaseDriverFactoryTest {

    private lateinit var dir: File
    private val key = "dGVzdC1kYXRhYmFzZS1rZXktMzItYnl0ZXMtbG9uZyE="

    @BeforeTest fun setUp() { dir = Files.createTempDirectory("db-test").toFile() }
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    private fun open(k: String = key): Database = DatabaseDriverFactory(k, dir).createDriver()

    private fun Database.addAccount(name: String) = transaction(this) {
        Accounts.insert {
            it[Accounts.name] = name
            it[Accounts.type] = "CHECKING"
            it[Accounts.currency] = "USD"
            it[Accounts.createdAt] = 0L
            it[Accounts.updatedAt] = 0L
        }
    }

    private fun Database.accountNames() = transaction(this) { Accounts.selectAll().map { it[Accounts.name] } }

    private fun config() = Properties().apply { File(dir, "finance.config").inputStream().use { load(it) } }

    private fun Database.columnNames(table: String): Set<String> = transaction(this) {
        val names = mutableSetOf<String>()
        exec("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE UPPER(TABLE_NAME) = '${table.uppercase()}'") { rs ->
            while (rs.next()) names += rs.getString(1).lowercase()
        }
        names
    }

    @Test
    fun `data written with the key is read back after reopening`() {
        open().addAccount("Checking")
        assertEquals(listOf("Checking"), open().accountNames())
        assertTrue(File(dir, "finance.mv.db").exists())
    }

    @Test
    fun `the database file does not open with a different key`() {
        open().addAccount("Checking")
        assertFails { open("c29tZS1vdGhlci1rZXktdGhhdC1pcy13cm9uZyEhISE=").accountNames() }
    }

    @Test
    fun `the database file is encrypted on disk`() {
        open().addAccount("Very Distinctive Account Name")
        val bytes = File(dir, "finance.mv.db").readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Very Distinctive Account Name"))
    }

    @Test
    fun `the first open writes a key-derivation config that later opens reuse`() {
        open()
        val first = config()
        assertEquals(16, Base64.getDecoder().decode(first.getProperty("salt")).size)
        assertEquals("100000", first.getProperty("iterations"))
        assertEquals("PBKDF2WithHmacSHA256", first.getProperty("algorithm"))

        open()
        assertEquals(first.getProperty("salt"), config().getProperty("salt"), "the salt must never change, or the DB is lost")
    }

    @Test
    fun `the config file is readable by its owner only`() {
        open()
        val path = File(dir, "finance.config").toPath()
        if (Files.getFileAttributeView(path, java.nio.file.attribute.PosixFileAttributeView::class.java) != null) {
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(path))
        }
    }

    @Test
    fun `a config with damaged iteration count or algorithm still opens the database`() {
        open().addAccount("Checking")
        val damaged = config().apply {
            setProperty("iterations", "0")
            setProperty("algorithm", "")
        }
        File(dir, "finance.config").outputStream().use { damaged.store(it, null) }
        assertEquals(listOf("Checking"), open().accountNames())

        damaged.setProperty("algorithm", "NoSuchKdf")
        damaged.setProperty("iterations", "100000")
        File(dir, "finance.config").outputStream().use { damaged.store(it, null) }
        assertEquals(listOf("Checking"), open().accountNames())
    }

    @Test
    fun `an older database's local-midnight dates are moved to UTC midnight once`() {
        val originalZone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            val ny = TimeZone.of("America/New_York")
            fun local(d: LocalDate) = d.atStartOfDayIn(ny).toEpochMilliseconds()
            fun utc(d: LocalDate) = d.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
            val march1 = LocalDate(2026, 3, 1)
            val june30 = LocalDate(2026, 6, 30)

            // A database as the old code left it: local-midnight dates and no migration recorded.
            val db = open()
            transaction(db) {
                SchemaMigrations.deleteAll()
                val accountId = Accounts.insert {
                    it[name] = "Checking"
                    it[type] = "CHECKING"
                    it[currency] = "USD"
                    it[createdAt] = 0L
                    it[updatedAt] = 0L
                }[Accounts.id]
                Transactions.insert {
                    it[Transactions.accountId] = accountId
                    it[date] = local(march1)
                    it[amount] = -100
                    it[createdAt] = 0L
                    it[updatedAt] = 0L
                }
                val holdingId = Holdings.insert {
                    it[Holdings.accountId] = accountId
                    it[symbol] = "VTI"
                    it[shares] = 1.0
                    it[costBasis] = 100
                }[Holdings.id]
                HoldingLots.insert {
                    it[HoldingLots.holdingId] = holdingId
                    it[acquiredDate] = local(june30)
                    it[shares] = 1.0
                    it[costBasis] = 100
                }
                SavingsGoals.insert {
                    it[name] = "Trip"
                    it[targetAmount] = 1000
                    it[deadline] = local(june30)
                    it[createdAt] = 0L
                }
                SavingsGoals.insert {
                    it[name] = "Someday"
                    it[targetAmount] = 1000
                    it[deadline] = null
                    it[createdAt] = 0L
                }
            }

            fun snapshot(d: Database) = transaction(d) {
                listOf(
                    Transactions.selectAll().single()[Transactions.date],
                    HoldingLots.selectAll().single()[HoldingLots.acquiredDate]
                ) + SavingsGoals.selectAll().map { it[SavingsGoals.deadline] }
            }

            val migrated = snapshot(open())
            assertEquals(listOf(utc(march1), utc(june30), utc(june30), null), migrated)

            // Reopening (even after the zone moves) must not shift anything again.
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Los_Angeles"))
            assertEquals(migrated, snapshot(open()))
        } finally {
            java.util.TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun `an older database gets the columns added since`() {
        val db = open()
        transaction(db) {
            exec("ALTER TABLE ${Transactions.tableName} DROP COLUMN imported_name")
        }
        assertFalse("imported_name" in db.columnNames(Transactions.tableName))

        val reopened = open()
        assertTrue("imported_name" in reopened.columnNames(Transactions.tableName))
        assertTrue("day_of_month" in reopened.columnNames(ScheduledTransactions.tableName))
    }

    @Test
    fun `an older database gets the loan escrow, ARM and scheduled-loan-payment storage`() {
        val db = open()
        transaction(db) {
            val accountId = Accounts.insert {
                it[Accounts.name] = "Mortgage"
                it[Accounts.type] = "LOAN"
                it[Accounts.currency] = "USD"
                it[Accounts.createdAt] = 0L
                it[Accounts.updatedAt] = 0L
            }[Accounts.id]
            LoanTermsTable.insert {
                it[LoanTermsTable.accountId] = accountId
                it[annualRateMilliPercent] = 6_000
                it[monthlyPayment] = 119_910L
                it[paymentDay] = 1
            }
            exec("ALTER TABLE ${LoanTermsTable.tableName} DROP COLUMN escrow_payment")
            exec("ALTER TABLE ${ScheduledTransactions.tableName} DROP COLUMN loan_account_id")
            exec("DROP TABLE ${LoanRateChanges.tableName}")
        }
        assertFalse("escrow_payment" in db.columnNames(LoanTermsTable.tableName))

        val reopened = open()
        assertTrue("escrow_payment" in reopened.columnNames(LoanTermsTable.tableName))
        assertTrue("loan_account_id" in reopened.columnNames(ScheduledTransactions.tableName))
        assertTrue("annual_rate_milli_percent" in reopened.columnNames(LoanRateChanges.tableName))
        val escrow = transaction(reopened) { LoanTermsTable.selectAll().map { it[LoanTermsTable.escrowPayment] } }
        assertEquals(listOf(0L), escrow, "existing loans start with no escrow")
    }

    @Test
    fun `an older database gets the alert settings tables`() {
        val db = open()
        transaction(db) {
            exec("DROP TABLE ${AlertThresholds.tableName}")
            exec("DROP TABLE ${HiddenAlerts.tableName}")
        }
        assertTrue(db.columnNames(AlertThresholds.tableName).isEmpty())

        val reopened = open()
        assertTrue("account_id" in reopened.columnNames(AlertThresholds.tableName))
        assertTrue("alert_key" in reopened.columnNames(HiddenAlerts.tableName))
    }

    @Test
    fun `an older database gets the saved CSV layouts table`() {
        val db = open()
        transaction(db) { exec("DROP TABLE ${com.financeapp.db.schema.CsvLayouts.tableName}") }
        assertTrue(db.columnNames(com.financeapp.db.schema.CsvLayouts.tableName).isEmpty())

        val reopened = open()
        val columns = reopened.columnNames(com.financeapp.db.schema.CsvLayouts.tableName)
        assertTrue("account_id" in columns && "header_signature" in columns && "flip_signs" in columns)
    }

    @Test
    fun `an older database gets the deleted trade rows table`() { // TODO 7.8
        val table = com.financeapp.db.schema.DeletedTradeRows.tableName
        val db = open()
        transaction(db) { exec("DROP TABLE $table") }
        assertTrue(db.columnNames(table).isEmpty())

        assertTrue("import_id" in open().columnNames(table))
    }

    @Test
    fun `an older database gets its splits and returns of capital recorded apart from their rows, once`() { // TODO 7.13
        val events = com.financeapp.db.schema.AppliedShareEvents
        val deleted = com.financeapp.db.schema.DeletedTradeRows.tableName
        val db = open()
        transaction(db) {
            val account = Accounts.insert {
                it[Accounts.name] = "Broker"; it[Accounts.type] = "INVESTMENT"; it[Accounts.createdAt] = 0L; it[Accounts.updatedAt] = 0L
            }[Accounts.id].value
            fun row(rowType: String, text: String?, at: Long) = Transactions.insert {
                it[Transactions.accountId] = account; it[Transactions.date] = at; it[Transactions.amount] = 0L
                it[Transactions.memo] = text; it[Transactions.transactionType] = rowType
                it[Transactions.createdAt] = at + 1; it[Transactions.updatedAt] = at + 1
            }
            row("SPLIT", "Split AAA 3-for-2", 100L)
            row("RETOFCAP", "Return of capital BBB", 200L)
            row("SHRSOUT", "Shares out CCC", 300L)
            row("SPLIT", "my own note", 400L) // changed by the user: nothing to read
            row("BUY", "Buy AAA", 500L)
            exec("DROP TABLE ${events.tableName}")
            exec("ALTER TABLE $deleted DROP COLUMN symbol")
            exec("DELETE FROM ${SchemaMigrations.tableName} WHERE \"name\" = '${AppliedShareEventsMigration.NAME}'")
        }

        fun recorded(from: Database) = transaction(from) {
            events.selectAll().map { listOf(it[events.kind], it[events.symbol], it[events.ratio], it[events.date], it[events.recordedAt]) }
        }
        val expected = listOf(
            listOf("SPLIT", "AAA", 1.5, 100L, 101L), listOf("RETOFCAP", "BBB", null, 200L, 201L), listOf("SHRSOUT", "CCC", null, 300L, 301L)
        )
        val reopened = open()
        assertTrue("symbol" in reopened.columnNames(deleted))
        assertEquals(expected, recorded(reopened))
        assertEquals(expected, recorded(open()))
    }

    @Test
    fun `an older database gets the short sale storage, empty, and keeps its snapshots`() = kotlinx.coroutines.runBlocking { // TODO 3.7
        val db = open()
        db.addAccount("Brokerage")
        val before = com.financeapp.data.repository.InvestmentRepositoryImpl(db)
        before.addHoldingPurchase(1, "VTI", null, 1.0, 100_00, 0L, null, null)
        before.updatePrice("VTI", 120_00, 0L)
        val noQuotes = com.financeapp.data.repository.QuoteRepositoryImpl(
            com.financeapp.test.mockYahooClient { respondJson("{}") }.first, before, com.financeapp.test.InMemoryPreferencesStore()
        )
        com.financeapp.data.repository.PerformanceRepositoryImpl(db, before, noQuotes)
            .createPortfolioSnapshot(com.financeapp.domain.model.SnapshotType.DAILY)
        transaction(db) {
            exec("DROP TABLE ${com.financeapp.db.schema.OtherGains.tableName}")
            exec("DROP TABLE ${com.financeapp.db.schema.ShortSales.tableName}")
            exec("ALTER TABLE ${com.financeapp.db.schema.HoldingSnapshots.tableName} DROP COLUMN short_sale_id")
        }

        val upgraded = open()
        val investments = com.financeapp.data.repository.InvestmentRepositoryImpl(upgraded)
        assertEquals(com.financeapp.domain.model.ShortTrades(), investments.getShortTrades())
        assertEquals(120_00L, investments.getPortfolio().first().single().marketValue)
        val performance = com.financeapp.data.repository.PerformanceRepositoryImpl(upgraded, investments, noQuotes)
        assertEquals(120_00L, performance.getLatestPortfolioSnapshot()!!.totalValue)
        assertEquals(1, transaction(upgraded) { com.financeapp.db.schema.HoldingSnapshots.selectAll().count().toInt() })
        val short = com.financeapp.domain.model.ImportedInvestmentTransaction(
            "S", LocalDate(2024, 1, 5), com.financeapp.domain.model.InvestmentAction.SELL_SHORT, "GME", null, 1.0, 20_00
        )
        assertEquals(1, investments.importInvestmentTransactions(1, listOf(short)).imported)
    }

    @Test
    fun `an older database gets the annual budgets table`() { // TODO 4.6
        val db = open()
        transaction(db) { exec("DROP TABLE ${AnnualBudgets.tableName}") }
        assertTrue(db.columnNames(AnnualBudgets.tableName).isEmpty())

        val reopened = open()
        assertTrue(listOf("category_id", "year", "amount").all { it in reopened.columnNames(AnnualBudgets.tableName) })
    }

    @Test
    fun `an older database gets the manual price table, with no symbol marked manual`() { // TODO 0.44a
        val table = com.financeapp.db.schema.ManualPriceSymbols
        val db = open()
        transaction(db) { exec("DROP TABLE ${table.tableName}") }
        assertTrue(db.columnNames(table.tableName).isEmpty())

        val reopened = open()
        assertTrue(listOf("symbol", "set_at").all { it in reopened.columnNames(table.tableName) })
        val manual = kotlinx.coroutines.runBlocking {
            com.financeapp.data.repository.InvestmentRepositoryImpl(reopened).getManuallyPricedSymbols()
        }
        assertTrue(manual.isEmpty())
    }

    @Test
    fun `an older database gets the category tax flag, off for existing categories`() {
        val db = open()
        transaction(db) {
            Categories.insert {
                it[Categories.name] = "Old"
                it[Categories.type] = "EXPENSE"
            }
            exec("ALTER TABLE ${Categories.tableName} DROP COLUMN is_tax_related")
        }
        assertFalse("is_tax_related" in db.columnNames(Categories.tableName))

        val reopened = open()
        assertTrue("is_tax_related" in reopened.columnNames(Categories.tableName))
        val flags = transaction(reopened) { Categories.selectAll().map { it[Categories.isTaxRelated] } }
        assertEquals(listOf(false), flags)
    }

    @Test
    fun `an older database gets the budget rollover flag, off for existing budgets`() {
        val db = open()
        transaction(db) {
            val categoryId = Categories.insert {
                it[Categories.name] = "Food"
                it[Categories.type] = "EXPENSE"
            }[Categories.id]
            Budgets.insert {
                it[Budgets.categoryId] = categoryId
                it[Budgets.amount] = 10_000L
                it[Budgets.year] = 2025
                it[Budgets.month] = 1
            }
            exec("ALTER TABLE ${Budgets.tableName} DROP COLUMN rollover")
        }
        assertFalse("rollover" in db.columnNames(Budgets.tableName))

        val reopened = open()
        assertTrue("rollover" in reopened.columnNames(Budgets.tableName))
        val flags = transaction(reopened) { Budgets.selectAll().map { it[Budgets.rollover] } }
        assertEquals(listOf(false), flags)
    }

    @Test
    fun `an older database gets the sale undo links, empty for sales already recorded`() {
        val db = open()
        val undoColumns = listOf("sale_group_id", "lot_id", "lot_notes", "cash_transaction_id")
        transaction(db) {
            val accountId = Accounts.insert {
                it[Accounts.name] = "Brokerage"
                it[Accounts.type] = "INVESTMENT"
                it[Accounts.createdAt] = 0L
                it[Accounts.updatedAt] = 0L
            }[Accounts.id]
            LotSales.insert {
                it[LotSales.accountId] = accountId
                it[LotSales.symbol] = "VTI"
                it[LotSales.acquiredDate] = 0L
                it[LotSales.saleDate] = 1L
                it[LotSales.shares] = 1.0
                it[LotSales.costBasis] = 100L
                it[LotSales.proceeds] = 150L
            }
            undoColumns.forEach { exec("ALTER TABLE ${LotSales.tableName} DROP COLUMN $it") }
        }
        assertTrue(undoColumns.none { it in db.columnNames(LotSales.tableName) })

        val reopened = open()
        assertTrue(undoColumns.all { it in reopened.columnNames(LotSales.tableName) })
        val links = transaction(reopened) {
            LotSales.selectAll().map { listOf(it[LotSales.saleGroupId], it[LotSales.lotId], it[LotSales.lotNotes], it[LotSales.cashTransactionId]) }
        }
        assertEquals(listOf(listOf<Any?>(null, null, null, null)), links)
    }

    @Test
    fun `an older database gets the covered flag on lots, unset, and keeps each sale's own flag`() {
        val db = open()
        val columns = listOf(HoldingLots.tableName to "covered", LotSales.tableName to "lot_covered", LotSales.tableName to "no_form_1099b")
        transaction(db) {
            val accountId = Accounts.insert {
                it[Accounts.name] = "Brokerage"; it[Accounts.type] = "INVESTMENT"; it[Accounts.createdAt] = 0L; it[Accounts.updatedAt] = 0L
            }[Accounts.id]
            val holdingId = Holdings.insert {
                it[Holdings.accountId] = accountId; it[Holdings.symbol] = "VTI"; it[Holdings.shares] = 1.0; it[Holdings.costBasis] = 100L
            }[Holdings.id]
            HoldingLots.insert {
                it[HoldingLots.holdingId] = holdingId; it[HoldingLots.acquiredDate] = 0L
                it[HoldingLots.shares] = 1.0; it[HoldingLots.costBasis] = 100L
            }
            for (reported in listOf(true, false)) LotSales.insert {
                it[LotSales.accountId] = accountId; it[LotSales.symbol] = "VTI"; it[LotSales.acquiredDate] = 0L; it[LotSales.saleDate] = 1L
                it[LotSales.shares] = 1.0; it[LotSales.costBasis] = 100L; it[LotSales.proceeds] = 150L; it[LotSales.covered] = reported
            }
            columns.forEach { (table, column) -> exec("ALTER TABLE $table DROP COLUMN $column") }
            exec("DROP TABLE ${com.financeapp.db.schema.IdenticalSymbols.tableName}")
        }
        assertTrue(columns.none { (table, column) -> column in db.columnNames(table) })

        transaction(open()) {
            assertEquals(0L, com.financeapp.db.schema.IdenticalSymbols.selectAll().count())
            assertEquals(listOf(false), HoldingLots.selectAll().map { it[HoldingLots.covered] })
            assertEquals(
                listOf(listOf(true, false, false), listOf(false, false, false)),
                LotSales.selectAll().orderBy(LotSales.id).map { listOf(it[LotSales.covered], it[LotSales.lotCovered], it[LotSales.noForm1099B]) }
            )
        }
    }

    @Test
    fun `an older database gets the rebalancing target mode, by symbol, keeping its minimum trade`() {
        val db = open()
        transaction(db) {
            com.financeapp.db.schema.RebalanceSettings.insert {
                it[com.financeapp.db.schema.RebalanceSettings.id] = 1
                it[com.financeapp.db.schema.RebalanceSettings.minTradeCents] = 250_00L
            }
            exec("ALTER TABLE ${com.financeapp.db.schema.RebalanceSettings.tableName} DROP COLUMN target_mode")
            exec("DROP TABLE ${com.financeapp.db.schema.AssetClassTargets.tableName}")
            exec("DROP TABLE ${com.financeapp.db.schema.SymbolAssetClasses.tableName}")
        }
        assertFalse("target_mode" in db.columnNames(com.financeapp.db.schema.RebalanceSettings.tableName))

        val reopened = open()
        val repo = com.financeapp.data.repository.TargetAllocationRepositoryImpl(reopened)
        kotlinx.coroutines.runBlocking {
            assertEquals(com.financeapp.domain.investments.TargetMode.SYMBOL, repo.observeTargetMode().first())
            assertEquals(250_00L, repo.observeMinTradeCents().first())
            assertTrue(repo.observeClassTargets().first().isEmpty())
            assertTrue(repo.observeAssetClasses().first().isEmpty())
        }
    }

    @Test
    fun `an older database holding duplicate import ids opens and gets the unique backstop`() {
        val db = open()
        val accountId = db.addAccount("Checking")[Accounts.id].value
        fun Database.addRow(importId: String) = transaction(this) {
            Transactions.insert {
                it[Transactions.accountId] = accountId
                it[Transactions.date] = 0L
                it[Transactions.amount] = -100L
                it[Transactions.importId] = importId
                it[Transactions.createdAt] = 0L
                it[Transactions.updatedAt] = 0L
            }
        }
        // Simulate a database from before TODO 0.18: no constraint, migration not recorded, a duplicate stored.
        transaction(db) {
            exec("ALTER TABLE ${Transactions.tableName} DROP CONSTRAINT ${ImportIdUniqueMigration.INDEX_NAME}")
            SchemaMigrations.deleteAll()
        }
        db.addRow("F1")
        db.addRow("F1")

        val reopened = open()
        val ids = transaction(reopened) { Transactions.selectAll().map { it[Transactions.importId] } }
        assertEquals(2, ids.size)
        assertEquals(1, ids.count { it == "F1" })
        assertTrue(runCatching { reopened.addRow("F1") }.isFailure, "duplicate import id accepted after reopening")
    }

    @Test
    fun `a database without its config is refused with the reason and no new config is written`() {
        File(dir, "finance.mv.db").writeText("an existing database")
        File(dir, "finance.config").delete()
        val error = assertFailsWith<IllegalStateException> { DatabaseDriverFactory("key", dir).createDriver() }
        assertTrue(error.message!!.contains("finance.config is missing"), error.message)
        assertFalse(File(dir, "finance.config").exists())
    }

    @Test
    fun `an older database links earlier loan payments to their interest and escrow, once`() = kotlinx.coroutines.runBlocking {
        val db = open()
        val accounts = com.financeapp.data.repository.AccountRepositoryImpl(db)
        val loans = com.financeapp.data.repository.LoanRepositoryImpl(db)
        val day = LocalDate(2026, 1, 1)
        suspend fun account(name: String, type: com.financeapp.domain.model.AccountType, cents: Long) =
            accounts.insertAccountWithOpeningBalance(com.financeapp.test.TestDataFactory.createTestAccount(name = name, type = type), cents, day)
        val loan = account("Mortgage", com.financeapp.domain.model.AccountType.LOAN, -20_000_000L)
        val checking = account("Checking", com.financeapp.domain.model.AccountType.CHECKING, 500_000L)
        loans.recordPayment(loan, checking, day, paymentCents = 150_000L, interestCents = 90_000L, escrowCents = 45_000L)
        // A row the user typed in, which only looks like part of a payment.
        com.financeapp.data.repository.TransactionRepositoryImpl(db).insertTransaction(
            com.financeapp.test.TestDataFactory.createTestTransaction(accountId = loan, amount = -7_00, date = day, memo = "Interest",
                createdAt = kotlin.time.Instant.fromEpochMilliseconds(1))
        )
        transaction(db) {
            exec("ALTER TABLE ${Transactions.tableName} DROP COLUMN IF EXISTS loan_payment_id")
            exec("DELETE FROM ${SchemaMigrations.tableName} WHERE \"name\" = '2026-12-loan-payment-links'")
        }
        accounts.cleanup()

        val reopened = open()
        assertTrue("loan_payment_id" in reopened.columnNames(Transactions.tableName))
        val transactions = com.financeapp.data.repository.TransactionRepositoryImpl(reopened)
        val leg = transaction(reopened) { Transactions.selectAll().single { it[Transactions.amount] == -195_000L }[Transactions.id].value }
        transactions.deleteTransaction(leg.toLong())
        val left = transaction(reopened) { Transactions.selectAll().map { it[Transactions.amount] }.sorted() }
        assertEquals(listOf(-20_000_000L, -7_00L, 500_000L), left)
    }

    @Test
    fun `an older database gets the snapshot and sale-time columns, unknown for existing rows`() {
        val db = open()
        val columns = listOf(
            LotSales.tableName to "recorded_at",
            com.financeapp.db.schema.HoldingSnapshots.tableName to "wash_adjustment",
            com.financeapp.db.schema.PortfolioSnapshots.tableName to "unpriced_cost_basis"
        )
        transaction(db) {
            com.financeapp.db.schema.PortfolioSnapshots.insert {
                it[com.financeapp.db.schema.PortfolioSnapshots.date] = 0L
                it[com.financeapp.db.schema.PortfolioSnapshots.totalValue] = 150L
                it[com.financeapp.db.schema.PortfolioSnapshots.totalCostBasis] = 100L
                it[com.financeapp.db.schema.PortfolioSnapshots.totalGainLoss] = 50L
            }
            columns.forEach { (table, column) -> exec("ALTER TABLE $table DROP COLUMN $column") }
        }
        assertTrue(columns.none { (table, column) -> column in db.columnNames(table) })

        val reopened = open()
        assertTrue(columns.all { (table, column) -> column in reopened.columnNames(table) })
        val unpriced = transaction(reopened) {
            com.financeapp.db.schema.PortfolioSnapshots.selectAll()
                .map { it[com.financeapp.db.schema.PortfolioSnapshots.unpricedCostBasis] }
        }
        assertEquals(listOf<Long?>(null), unpriced)
    }

    @Test
    fun `an older database's built-in Credit Card Payment becomes a transfer category, once`() {
        val marker = "2026-12-credit-card-payment-transfer"
        class Ids(val builtIn: Int, val child: Int, val debt: Int, val own: Int, val topLevel: Int)
        val ids = transaction(open()) {
            SchemaMigrations.deleteWhere { SchemaMigrations.name eq marker }
            fun category(n: String, parent: Int? = null) = Categories.insert {
                it[Categories.name] = n; it[Categories.type] = "EXPENSE"; it[Categories.parentId] = parent
            }[Categories.id].value
            val debt = category("Debt Payments")
            val builtIn = category("Credit Card Payment", debt)
            val child = category("Visa", builtIn)
            val own = category("Credit Card Payment", category("Business"))
            val topLevel = category("Credit Card Payment")
            val account = Accounts.insert {
                it[Accounts.name] = "Checking"; it[Accounts.type] = "CHECKING"; it[Accounts.createdAt] = 0L; it[Accounts.updatedAt] = 0L
            }[Accounts.id].value
            Transactions.insert {
                it[Transactions.accountId] = account; it[Transactions.date] = 0L; it[Transactions.amount] = -50_000L
                it[Transactions.categoryId] = builtIn; it[Transactions.createdAt] = 0L; it[Transactions.updatedAt] = 0L
            }
            Budgets.insert {
                it[Budgets.categoryId] = builtIn; it[Budgets.amount] = 50_000L; it[Budgets.year] = 2026; it[Budgets.month] = 1
            }
            Ids(builtIn, child, debt, own, topLevel)
        }

        val migrated = open()
        fun Database.category(id: Int) = transaction(this) {
            Categories.selectAll().where { Categories.id eq id }.single().let { it[Categories.type] to it[Categories.parentId]?.value }
        }
        assertEquals("TRANSFER" to null, migrated.category(ids.builtIn))
        assertEquals("EXPENSE" to ids.debt, migrated.category(ids.child), "its own subcategory stays under an expense category")
        assertEquals("EXPENSE", migrated.category(ids.own).first)
        assertEquals("EXPENSE" to null, migrated.category(ids.topLevel))
        transaction(migrated) {
            assertEquals(ids.builtIn, Transactions.selectAll().single()[Transactions.categoryId]?.value)
            assertEquals(ids.builtIn, Budgets.selectAll().single()[Budgets.categoryId].value)
            // Put it back by hand: a second launch must leave it alone.
            Categories.update({ Categories.id eq ids.builtIn }) { it[Categories.type] = "EXPENSE"; it[Categories.parentId] = ids.debt }
        }
        assertEquals("EXPENSE" to ids.debt, open().category(ids.builtIn))
    }

    /** A database as the removed Connections screen left it: two connections, one linked to an account. */
    private fun oldBankConnections(): Database = open().also { db ->
        val account = db.addAccount("Checking")[Accounts.id].value
        transaction(db) {
            exec("CREATE TABLE IF NOT EXISTS BankConnection (id INT AUTO_INCREMENT PRIMARY KEY, bank_name VARCHAR(255) NOT NULL, user_id VARCHAR(255) NOT NULL, last_synced BIGINT, created_at BIGINT NOT NULL)")
            exec("CREATE TABLE IF NOT EXISTS ConnectedAccount (id INT AUTO_INCREMENT PRIMARY KEY, connection_id INT NOT NULL REFERENCES BankConnection(id), local_account_id INT NOT NULL REFERENCES ${Accounts.tableName}(id), remote_account_id VARCHAR(255) NOT NULL, account_type VARCHAR(50) NOT NULL)")
            exec("INSERT INTO BankConnection (id, bank_name, user_id, created_at) VALUES (3, 'Bank', 'user', 0), (8, 'Broker', 'user', 0)")
            exec("INSERT INTO ConnectedAccount (connection_id, local_account_id, remote_account_id, account_type) VALUES (3, $account, 'R1', 'CHECKING')")
        }
    }

    private fun openWith(runner: FakeRunner): Database =
        DatabaseDriverFactory(key, dir, BankLoginCleanup("Mac OS X", dir, runner, FakeSecretService())).createDriver()

    @Test
    fun `an older database loses its bank connections and their saved logins, and keeps its accounts`() {
        oldBankConnections()
        val keychain = FakeRunner { command, _ -> if ("bank_connection_8" in command) FakeRunner.fail(44) else FakeRunner.ok("") }

        val db = openWith(keychain)

        assertEquals(
            listOf("bank_connection_3", "bank_connection_8").map {
                listOf("security", "delete-generic-password", "-s", "com.financeapp.credentials", "-a", it)
            },
            keychain.calls
        )
        assertTrue(db.columnNames("ConnectedAccount").isEmpty())
        assertTrue(db.columnNames("BankConnection").isEmpty())
        assertEquals(listOf("Checking"), db.accountNames())

        openWith(keychain)
        assertEquals(2, keychain.calls.size, "a database without connections never touches the Keychain")
    }

    @Test
    fun `a saved login the Keychain won't delete is tried again on the next open`() {
        oldBankConnections()
        val refusing = FakeRunner { _, _ -> FakeRunner.fail(1) }

        val db = openWith(refusing)
        assertTrue("id" in db.columnNames("BankConnection"), "the list of logins is kept until they are gone")
        assertTrue(db.columnNames("ConnectedAccount").isEmpty(), "account links go either way")
        assertEquals(listOf("Checking"), db.accountNames())

        assertTrue(openWith(FakeRunner()).columnNames("BankConnection").isEmpty())
    }
}
