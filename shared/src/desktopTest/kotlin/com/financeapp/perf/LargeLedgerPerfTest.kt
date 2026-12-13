package com.financeapp.perf

import com.financeapp.data.fileimport.CsvImportConfig
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.Budgets
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Tags
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.ReportType
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.test.ImportTestStack
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.dashboard.DashboardViewModel
import com.financeapp.ui.reports.ReportsViewModel
import com.financeapp.ui.search.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.Assume
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * TODO 7.1: times the main read paths over a 21-year ledger (about 75,000 transactions).
 *
 * Opt-in, so the normal suite stays fast:
 *   ./gradlew :shared:desktopTest -Pperf --tests '*LargeLedgerPerfTest'
 * Results are printed and written to shared/build/reports/large-ledger-perf.txt.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LargeLedgerPerfTest {

    @Test
    fun timeLargeLedger() {
        Assume.assumeTrue("set -Pperf to run", System.getProperty("financeapp.perf") == "true")
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setTestMain(dispatcher)
        try {
            runTest(dispatcher, timeout = 30.minutes) { run(dispatcher) }
        } finally {
            Dispatchers.resetTestMain()
        }
    }

    private val today = LocalDate(2026, 12, 12)
    private val results = mutableListOf<String>()

    private suspend fun TestScope.run(dispatcher: kotlinx.coroutines.test.TestDispatcher) {
        val db = createTestDatabase()
        val seedStart = System.nanoTime()
        val seed = LedgerSeed.seed(db, today)
        // The extra query indexes DatabaseDriverFactory adds at startup.
        transaction(db) {
            exec("CREATE INDEX IF NOT EXISTS idx_transaction_date ON ${Transactions.tableName}(\"${Transactions.date.name}\")")
            exec("CREATE INDEX IF NOT EXISTS idx_transaction_cleared ON ${Transactions.tableName}(is_cleared)")
        }
        record("seed ${seed.transactionCount} transactions (not app code)", (System.nanoTime() - seedStart) / 1_000_000.0)

        val stack = ImportTestStack(db, dispatcher)
        val txns = stack.transactionRepository
        val accounts = stack.accountRepository
        val budgets = BudgetRepositoryImpl(db, dispatcher, txns.transactionChanges)
        testScheduler.advanceUntilIdle()

        time("accounts with balances") { accounts.getAccountsWithBalances().first() }
        time("register: main checking (with details)") { txns.getTransactionsWithDetailsByAccount(seed.checking).first() }
        time("all transactions with details (search/forecast/alerts)") { txns.getAllTransactionsWithDetails().first() }
        time("recent 5 transactions") { txns.getRecentTransactions(5) }
        time("dashboard spending by category (this month)") { txns.getSpendingByCategory() }
        time("report source: this year with details") {
            txns.getTransactionsWithDetailsByDateRange(LocalDate(2026, 1, 1), LocalDate(2026, 12, 31)).first()
        }
        time("budgets with spending (rollover chains)") { budgets.getBudgetsWithSpendingByMonth(2026, 12).first() }

        time("dashboard VM: open until loaded") {
            val vm = DashboardViewModel(accounts, txns, NoPrefs, budgets, today = { today })
            testScheduler.advanceTimeBy(1); testScheduler.runCurrent()
            check(!vm.uiState.value.isLoading)
            vm.cleanup()
        }
        time("reports VM: net worth trend (all time)") {
            val vm = ReportsViewModel(txns, accounts, stack.categoryRepository, stack.tagRepository, today = { today })
            vm.setPeriod(com.financeapp.domain.model.ReportPeriod.ALL_TIME)
            vm.setReportType(ReportType.NET_WORTH)
            testScheduler.advanceUntilIdle()
            check(vm.uiState.value.netWorthReport.history.isNotEmpty())
            vm.cleanup()
        }
        time("reports VM: spending, all time") {
            val vm = ReportsViewModel(txns, accounts, stack.categoryRepository, stack.tagRepository, today = { today })
            vm.setPeriod(com.financeapp.domain.model.ReportPeriod.ALL_TIME)
            vm.setReportType(ReportType.SPENDING_BY_CATEGORY)
            testScheduler.advanceUntilIdle()
            vm.cleanup()
        }
        val search = SearchViewModel(txns, stack.tagRepository, accounts)
        testScheduler.advanceUntilIdle()
        time("search VM: type a query (in-memory filter)") { search.updateSearchQuery("grocer") }
        search.dispose()

        time("subscription rescan") { stack.subscriptionRepository.rescan() }

        var importRun = 0
        time("import 500-row CSV into main checking") {
            importRun++
            val csv = buildString {
                appendLine("Date,Amount,Description")
                repeat(500) { i ->
                    val d = today.plus(-(i % 60), DateTimeUnit.DAY)
                    appendLine("${d.monthNumber.toString().padStart(2, '0')}/${d.dayOfMonth.toString().padStart(2, '0')}/${d.year},-${(i % 90) + 1}.${importRun}5,Import payee ${i % 40} run $importRun row $i")
                }
            }
            stack.importRepository.importCsvFile(csv, seed.checking, CsvImportConfig(dateColumn = 0, amountColumn = 1, descriptionColumn = 2)).getOrThrow()
        }

        time("delete an account holding ${seed.oldAccountRows} transactions", repeat = 1) {
            accounts.deleteAccount(seed.oldChecking)
        }

        val report = results.joinToString("\n")
        println("\n=== Large ledger timings (ms, median of runs) ===\n$report")
        File("build/reports").mkdirs()
        File("build/reports/large-ledger-perf.txt").writeText(report + "\n")
        assertTrue(results.isNotEmpty())
    }

    private fun record(name: String, ms: Double) {
        results += "%-58s %9.1f".format(name, ms)
    }

    /** One warm-up run, then the median of [repeat] runs. */
    private suspend fun TestScope.time(name: String, repeat: Int = 3, block: suspend TestScope.() -> Unit) {
        if (repeat > 1) block()
        val runs = (1..repeat).map {
            val start = System.nanoTime()
            block()
            (System.nanoTime() - start) / 1_000_000.0
        }.sorted()
        record(name, runs[runs.size / 2])
    }

    private object NoPrefs : PreferencesRepository {
        override suspend fun getThemeMode(): String? = null
        override suspend fun setThemeMode(mode: String) = Unit
        override suspend fun getDashboardConfig(): String? = null
        override suspend fun setDashboardConfig(config: String) = Unit
        override suspend fun isSubscriptionInitialScanDone() = true
        override suspend fun markSubscriptionInitialScanDone() = Unit
        override suspend fun isOnboardingDone() = true
        override suspend fun markOnboardingDone() = Unit
    }
}

/** A synthetic ledger: 21 years of daily spending, paychecks, transfers, splits and tags. */
object LedgerSeed {
    class Seeded(val checking: Long, val oldChecking: Long, val transactionCount: Int, val oldAccountRows: Int)

    private class Row(
        val account: Int, val date: Long, val amount: Long, val payee: Int?, val category: Int?,
        val memo: String?, val cleared: Boolean
    )

    fun seed(db: Database, today: LocalDate, years: Int = 21, perDay: Int = 9): Seeded = transaction(db) {
        val random = Random(7)
        fun account(name: String, type: String) = Accounts.batchInsert(listOf(name)) {
            this[Accounts.name] = it; this[Accounts.type] = type
            this[Accounts.createdAt] = 0L; this[Accounts.updatedAt] = 0L
        }.single()[Accounts.id].value
        val checking = account("Checking", "CHECKING")
        val savings = account("Savings", "SAVINGS")
        val visa = account("Visa", "CREDIT_CARD")
        val amex = account("Amex", "CREDIT_CARD")
        val oldChecking = account("Old Checking", "CHECKING")
        val spendAccounts = listOf(checking, visa, amex, oldChecking)

        val parents = Categories.batchInsert(listOf("Housing", "Food", "Auto", "Health", "Fun", "Shopping")) {
            this[Categories.name] = it; this[Categories.type] = "EXPENSE"
        }.map { it[Categories.id].value }
        val children = Categories.batchInsert(parents.flatMap { p -> (1..4).map { p to it } }) { (p, i) ->
            this[Categories.name] = "Sub $p.$i"; this[Categories.type] = "EXPENSE"; this[Categories.parentId] = p
        }.map { it[Categories.id].value }
        val salary = Categories.batchInsert(listOf("Salary")) {
            this[Categories.name] = it; this[Categories.type] = "INCOME"
        }.single()[Categories.id].value
        val expense = parents + children

        val payees = Payees.batchInsert((1..600).toList()) {
            this[Payees.name] = if (it % 10 == 0) "Grocer $it" else "Payee $it"
        }.map { it[Payees.id].value }
        val tags = Tags.batchInsert(listOf("Tax", "Vacation", "Reimburse", "Gift")) { this[Tags.name] = it }
            .map { it[Tags.id].value }

        val start = LocalDate(today.year - years + 1, 1, 1)
        val rows = ArrayList<Row>()
        var day = start
        while (day <= today) {
            val millis = day.toStoredMillis()
            val old = day < LocalDate(today.year - 8, 1, 1)
            repeat(perDay) {
                var acct = spendAccounts[random.nextInt(3)]
                if (old && acct == checking) acct = oldChecking
                rows += Row(acct, millis, -random.nextLong(100, 20_000), payees.random(random), expense.random(random),
                    if (random.nextInt(5) == 0) "memo ${random.nextInt(1000)}" else null, day < today.plus(-30, DateTimeUnit.DAY))
            }
            if (day.dayOfMonth == 1 || day.dayOfMonth == 15) {
                rows += Row(if (old) oldChecking else checking, millis, 250_000, payees[0], salary, "Paycheck", true)
            }
            day = day.plus(1, DateTimeUnit.DAY)
        }
        val now = 0L
        val ids = Transactions.batchInsert(rows, shouldReturnGeneratedValues = true) { r ->
            this[Transactions.accountId] = r.account; this[Transactions.date] = r.date
            this[Transactions.amount] = r.amount; this[Transactions.payeeId] = r.payee
            this[Transactions.categoryId] = r.category; this[Transactions.memo] = r.memo
            this[Transactions.isCleared] = r.cleared; this[Transactions.isReconciled] = r.cleared
            this[Transactions.createdAt] = now; this[Transactions.updatedAt] = now
        }.map { it[Transactions.id].value }

        // 4% of spending rows are splits into two categories; 5% carry a tag.
        val splitRows = ids.indices.filter { rows[it].amount < 0 && random.nextInt(25) == 0 }
        SplitItems.batchInsert(splitRows.flatMap { listOf(it to 0, it to 1) }) { (i, half) ->
            val total = rows[i].amount
            this[SplitItems.transactionId] = ids[i]
            this[SplitItems.categoryId] = expense.random(random)
            this[SplitItems.amount] = if (half == 0) total / 2 else total - total / 2
        }
        val tagged = ids.indices.filter { random.nextInt(20) == 0 }
        TransactionTags.batchInsert(tagged) { i ->
            this[TransactionTags.transactionId] = ids[i]; this[TransactionTags.tagId] = tags.random(random)
        }

        // A monthly transfer from checking to savings, as linked pairs.
        var month = start
        var transfers = 0
        while (month <= today) {
            val millis = month.plus(2, DateTimeUnit.DAY).toStoredMillis()
            val from = if (month < LocalDate(today.year - 8, 1, 1)) oldChecking else checking
            val pair = Transactions.batchInsert(listOf(from to -50_000L, savings to 50_000L)) { (a, amt) ->
                this[Transactions.accountId] = a; this[Transactions.date] = millis; this[Transactions.amount] = amt
                this[Transactions.memo] = "Transfer"; this[Transactions.isCleared] = true
                this[Transactions.createdAt] = now; this[Transactions.updatedAt] = now
            }.map { it[Transactions.id].value }
            Transactions.update({ Transactions.id eq pair[0] }) { it[transferId] = pair[1] }
            Transactions.update({ Transactions.id eq pair[1] }) { it[transferId] = pair[0] }
            transfers += 2
            month = month.plus(1, DateTimeUnit.MONTH)
        }

        // Rolling-over budgets for every expense category over the last 5 years.
        val budgetMonths = (0 until 60).map { today.plus(-it, DateTimeUnit.MONTH) }
        Budgets.batchInsert(expense.flatMap { c -> budgetMonths.map { c to it } }) { (c, m) ->
            this[Budgets.categoryId] = c; this[Budgets.amount] = 40_000L
            this[Budgets.year] = m.year; this[Budgets.month] = m.monthNumber; this[Budgets.rollover] = true
        }

        Seeded(
            checking = checking.toLong(),
            oldChecking = oldChecking.toLong(),
            transactionCount = rows.size + transfers,
            oldAccountRows = rows.count { it.account == oldChecking } + transfers / 2
        )
    }
}
