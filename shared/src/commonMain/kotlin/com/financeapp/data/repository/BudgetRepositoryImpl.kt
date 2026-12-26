package com.financeapp.data.repository

import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.db.schema.AnnualBudgets
import com.financeapp.db.schema.Budgets
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.AnnualBudgetWithSpending
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetPeriodConflictException
import com.financeapp.domain.model.BudgetWithSpending
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.reporting.SimpleSpendingSource
import com.financeapp.domain.reporting.expandSpendingLines
import com.financeapp.domain.repository.BudgetRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class BudgetRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val transactionChanges: Flow<Long> = flowOf(0L)
) : BudgetRepository {

    // Trigger for reactive budget updates
    private val budgetRefreshTrigger = MutableStateFlow(0L)

    override fun notifyBudgetsChanged() {
        budgetRefreshTrigger.value += 1
    }

    override fun getBudgetsByMonth(year: Int, month: Int): Flow<List<Budget>> =
        budgetRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Budgets
                        .selectAll().where { (Budgets.year eq year) and (Budgets.month eq month) }
                        .map { it.toDomain() }
                }
            }
        }

    // Spending is derived from transactions, so it must recompute on transaction changes too —
    // not only on budget edits — or the Budget screen/dashboard widget show stale "spent" (H7).
    override fun getBudgetsWithSpendingByMonth(year: Int, month: Int): Flow<List<BudgetWithSpending>> =
        combine(budgetRefreshTrigger, transactionChanges) { _, _ -> }.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                // Get all budgets for the month
                val budgets = Budgets
                    .selectAll().where { (Budgets.year eq year) and (Budgets.month eq month) }
                    .map { it.toDomain() }

                val categoryRows = Categories.selectAll().toList()
                val categoryNames = categoryRows.associate {
                    it[Categories.id].value.toLong() to it[Categories.name]
                }
                val parentOf = budgetParents(categoryRows)

                // One read of every month the rollover chains reach back to, instead of one query
                // per month: five years of rolling budgets made the Budget screen take ~1 s (TODO 7.1).
                val chains = rolloverChains(budgets)
                val months = chains.values.flatten().mapTo(hashSetOf(year to month)) { it.year to it.month }
                val spending = spendingByMonth(months, parentOf)
                val spentThisMonth = spending[year to month].orEmpty()
                val carryovers = chains.mapValues { (_, chain) ->
                    chain.fold(0L) { carry, b ->
                        b.amount + carry - (spending[b.year to b.month]?.get(b.categoryId) ?: 0L)
                    }
                }
                val budgetedCategoryIds = budgets.map { it.categoryId }.toSet()

                    // Combine budgets with spending
                    budgets.map { budget ->
                        val spent = spentThisMonth[budget.categoryId] ?: 0L
                        val carryover = carryovers[budget.categoryId] ?: 0L
                        val available = budget.amount + carryover
                        val remaining = available - spent
                        val percentUsed = when {
                            available > 0 -> ((spent * 100) / available).toInt()
                            // Last month's overspend used up this month's budget already.
                            carryover < 0 && remaining < 0 -> 100
                            else -> 0
                        }

                        BudgetWithSpending(
                            budget = budget,
                            categoryName = categoryNames[budget.categoryId] ?: "Unknown",
                            spent = spent,
                            remaining = remaining,
                            percentUsed = percentUsed,
                            carryover = carryover,
                            rolledIntoParentBudget = selfAndAncestors(budget.categoryId, parentOf)
                                .drop(1).any { it in budgetedCategoryIds }
                        )
                    }
                }
            }
        }

    override suspend fun getBudgetById(id: Long): Budget? = withContext(ioDispatcher) {
        transaction(database) {
            Budgets.selectAll().where { Budgets.id eq id.toInt() }
                .singleOrNull()
                ?.toDomain()
        }
    }

    override suspend fun getBudgetForCategoryAndMonth(
        categoryId: Long,
        year: Int,
        month: Int
    ): Budget? = withContext(ioDispatcher) {
        transaction(database) {
            Budgets.selectAll().where {
                (Budgets.categoryId eq categoryId.toInt()) and
                (Budgets.year eq year) and
                (Budgets.month eq month)
            }
                .singleOrNull()
                ?.toDomain()
        }
    }

    override suspend fun insertOrUpdateBudget(budget: Budget): Long = withContext(ioDispatcher) {
        val id = transaction(database) {
            if (!AnnualBudgets.selectAll().where {
                    (AnnualBudgets.categoryId eq budget.categoryId.toInt()) and (AnnualBudgets.year eq budget.year)
                }.empty()
            ) {
                throw BudgetPeriodConflictException(
                    "${categoryName(budget.categoryId)} has an annual budget for ${budget.year}"
                )
            }
            // Check if exists
            val existing = Budgets.selectAll().where {
                (Budgets.categoryId eq budget.categoryId.toInt()) and
                (Budgets.year eq budget.year) and
                (Budgets.month eq budget.month)
            }.singleOrNull()

            if (existing != null) {
                // Update existing
                Budgets.update({
                    (Budgets.categoryId eq budget.categoryId.toInt()) and
                    (Budgets.year eq budget.year) and
                    (Budgets.month eq budget.month)
                }) {
                    it[amount] = budget.amount
                    it[rollover] = budget.rollover
                }
                existing[Budgets.id].value.toLong()
            } else {
                // Insert new
                Budgets.insert {
                    it[categoryId] = budget.categoryId.toInt()
                    it[amount] = budget.amount
                    it[year] = budget.year
                    it[month] = budget.month
                    it[rollover] = budget.rollover
                }[Budgets.id].value.toLong()
            }
        }
        notifyBudgetsChanged()
        id
    }

    override suspend fun copyBudgets(fromYear: Int, fromMonth: Int, toYear: Int, toMonth: Int): Int {
        if (fromYear == toYear && fromMonth == toMonth) return 0
        val copied = withContext(ioDispatcher) {
            transaction(database) {
                // Budgeted this month already, or budgeted by the year instead (TODO 4.6).
                val already = Budgets.selectAll()
                    .where { (Budgets.year eq toYear) and (Budgets.month eq toMonth) }
                    .map { it[Budgets.categoryId].value }
                    .toSet() + AnnualBudgets.selectAll()
                    .where { AnnualBudgets.year eq toYear }
                    .map { it[AnnualBudgets.categoryId].value }
                val source = Budgets.selectAll()
                    .where { (Budgets.year eq fromYear) and (Budgets.month eq fromMonth) }
                    .map { it.toDomain() }
                    .filter { it.categoryId.toInt() !in already }
                source.forEach { src ->
                    Budgets.insert {
                        it[categoryId] = src.categoryId.toInt()
                        it[amount] = src.amount
                        it[year] = toYear
                        it[month] = toMonth
                        it[rollover] = src.rollover
                    }
                }
                source.size
            }
        }
        if (copied > 0) notifyBudgetsChanged()
        return copied
    }

    override suspend fun updateBudget(budget: Budget): Unit = withContext(ioDispatcher) {
        transaction(database) {
            Budgets.update({ Budgets.id eq budget.id.toInt() }) {
                it[amount] = budget.amount
                it[rollover] = budget.rollover
            }
        }
        notifyBudgetsChanged()
    }

    override suspend fun deleteBudget(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            Budgets.deleteWhere { Budgets.id eq id.toInt() }
        }
        notifyBudgetsChanged()
    }

    override fun getAnnualBudgetsWithSpending(year: Int, throughMonth: Int): Flow<List<AnnualBudgetWithSpending>> {
        require(throughMonth in 1..12) { "month must be 1-12, was $throughMonth" }
        return combine(budgetRefreshTrigger, transactionChanges) { _, _ -> }.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    val budgets = AnnualBudgets.selectAll().where { AnnualBudgets.year eq year }.map { it.toAnnualDomain() }
                    if (budgets.isEmpty()) return@transaction emptyList()
                    val categoryRows = Categories.selectAll().toList()
                    val categoryNames = categoryRows.associate { it[Categories.id].value.toLong() to it[Categories.name] }
                    val parentOf = budgetParents(categoryRows)
                    val start = LocalDate(year, 1, 1)
                    val end = nextMonth(year, throughMonth).let { (y, m) -> LocalDate(y, m, 1) }
                    val spent = netOutflowInSpan(start.toStoredMillis(), end.toStoredMillis(), parentOf)
                    val budgetedCategoryIds = budgets.map { it.categoryId }.toSet()
                    budgets.map { budget ->
                        AnnualBudgetWithSpending(
                            budget = budget,
                            categoryName = categoryNames[budget.categoryId] ?: "Unknown",
                            spent = spent[budget.categoryId] ?: 0L,
                            throughMonth = throughMonth,
                            rolledIntoParentBudget = selfAndAncestors(budget.categoryId, parentOf)
                                .drop(1).any { it in budgetedCategoryIds }
                        )
                    }
                }
            }
        }
    }

    override suspend fun getAnnualBudget(categoryId: Long, year: Int): AnnualBudget? = withContext(ioDispatcher) {
        transaction(database) {
            AnnualBudgets.selectAll()
                .where { (AnnualBudgets.categoryId eq categoryId.toInt()) and (AnnualBudgets.year eq year) }
                .singleOrNull()
                ?.toAnnualDomain()
        }
    }

    override suspend fun insertOrUpdateAnnualBudget(budget: AnnualBudget): Long = withContext(ioDispatcher) {
        val id = transaction(database) {
            val cid = budget.categoryId.toInt()
            if (!Budgets.selectAll().where { (Budgets.categoryId eq cid) and (Budgets.year eq budget.year) }.empty()) {
                throw BudgetPeriodConflictException(
                    "${categoryName(budget.categoryId)} has monthly budgets in ${budget.year}"
                )
            }
            val existing = AnnualBudgets.selectAll()
                .where { (AnnualBudgets.categoryId eq cid) and (AnnualBudgets.year eq budget.year) }
                .singleOrNull()
            if (existing != null) {
                AnnualBudgets.update({ AnnualBudgets.id eq existing[AnnualBudgets.id] }) { it[amount] = budget.amount }
                existing[AnnualBudgets.id].value.toLong()
            } else {
                AnnualBudgets.insert {
                    it[categoryId] = cid
                    it[year] = budget.year
                    it[amount] = budget.amount
                }[AnnualBudgets.id].value.toLong()
            }
        }
        notifyBudgetsChanged()
        id
    }

    override suspend fun deleteAnnualBudget(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            AnnualBudgets.deleteWhere { AnnualBudgets.id eq id.toInt() }
        }
        notifyBudgetsChanged()
    }

    /** The category's name, for messages; runs inside the caller's transaction. */
    private fun categoryName(categoryId: Long): String =
        Categories.selectAll().where { Categories.id eq categoryId.toInt() }.singleOrNull()?.get(Categories.name)
            ?: "This category"

    /**
     * Net outflow per category over [startMillis, endMillis), counting each line against its category
     * and every ancestor. Unlike [spendingByMonth], refunds net against purchases across the whole span
     * before a category's total is floored at 0, so a March refund of a January purchase cancels it.
     * Transfers are excluded. Runs inside the caller's transaction.
     */
    private fun netOutflowInSpan(startMillis: Long, endMillis: Long, parentOf: Map<Long, Long?>): Map<Long, Long> {
        val sources = Transactions
            .select(Transactions.id, Transactions.categoryId, Transactions.amount)
            .where {
                (Transactions.date greaterEq startMillis) and
                (Transactions.date less endMillis) and
                Transactions.transferId.isNull()
            }
            .map {
                SimpleSpendingSource(
                    id = it[Transactions.id].value.toLong(),
                    categoryId = it[Transactions.categoryId]?.value?.toLong(),
                    amount = it[Transactions.amount],
                    transferId = null
                )
            }
        val net = HashMap<Long, Long>()
        expandSpendingLines(sources, loadSplits(sources.map { it.id }))
            .filter { it.categoryId != null }
            .forEach { line ->
                for (categoryId in selfAndAncestors(line.categoryId!!, parentOf)) {
                    net[categoryId] = (net[categoryId] ?: 0L) - line.amount
                }
            }
        return net.mapValues { (_, n) -> maxOf(0L, n) }
    }

    override suspend fun getExpenseCategories(): List<Pair<Long, String>> = withContext(ioDispatcher) {
        transaction(database) {
            Categories
                .selectAll().where { Categories.type eq CategoryType.EXPENSE.name }
                .map { it[Categories.id].value.toLong() to it[Categories.name] }
        }
    }


    /**
     * Net outflow per category in each of [months], counting each line against its category and every
     * ancestor (so a "Housing" budget includes "Housing > Rent", as reports do). Refunds (inflows)
     * reduce it; a category whose refunds exceed its purchases counts as 0. Transfers are excluded.
     * Reads the span from the earliest to the latest month in one query. Runs inside the caller's
     * transaction.
     */
    private fun spendingByMonth(
        months: Set<Pair<Int, Int>>,
        parentOf: Map<Long, Long?>
    ): Map<Pair<Int, Int>, Map<Long, Long>> {
        if (months.isEmpty()) return emptyMap()
        val first = months.minWith(compareBy({ it.first }, { it.second }))
        val last = months.maxWith(compareBy({ it.first }, { it.second }))
        val startMillis = LocalDate(first.first, first.second, 1).toStoredMillis()
        val endMillis = nextMonth(last.first, last.second).let { (y, m) -> LocalDate(y, m, 1) }.toStoredMillis()

        // Load the span's non-transfer transactions and expand any split transactions into
        // their per-category lines, so a split purchase counts against each split's budget.
        // Transfers move money between the user's own accounts and are not spending, so they
        // are excluded (consistent with the dashboard and the spending report).
        val sourcesByMonth = Transactions
            .select(Transactions.id, Transactions.categoryId, Transactions.amount, Transactions.date)
            .where {
                (Transactions.date greaterEq startMillis) and
                (Transactions.date less endMillis) and
                Transactions.transferId.isNull()
            }
            .map {
                val date = it[Transactions.date].toCalendarDate()
                (date.year to date.monthNumber) to SimpleSpendingSource(
                    id = it[Transactions.id].value.toLong(),
                    categoryId = it[Transactions.categoryId]?.value?.toLong(),
                    amount = it[Transactions.amount],
                    transferId = null
                )
            }
            .filter { (ym, _) -> ym in months }
            .groupBy({ it.first }, { it.second })

        val splitsByTransactionId = loadSplits(sourcesByMonth.values.flatten().map { it.id })

        return months.associateWith { ym ->
            val netOutflowByCategory = HashMap<Long, Long>()
            expandSpendingLines(sourcesByMonth[ym].orEmpty(), splitsByTransactionId)
                .filter { it.categoryId != null }
                .forEach { line ->
                    for (categoryId in selfAndAncestors(line.categoryId!!, parentOf)) {
                        netOutflowByCategory[categoryId] = (netOutflowByCategory[categoryId] ?: 0L) - line.amount
                    }
                }
            netOutflowByCategory.mapValues { (_, net) -> maxOf(0L, net) }
        }
    }

    /**
     * For each of [budgets] (all one month), the same category's earlier budgets that carry into it,
     * oldest first (TODO 4.1): the unbroken run of previous months whose budget for the category rolls
     * over. The run stops at a month with no budget for the category or one that doesn't roll over.
     * Each month then leaves (amount + carried in - spent) for the next. Runs inside the caller's
     * transaction.
     */
    private fun rolloverChains(budgets: List<Budget>): Map<Long, List<Budget>> {
        if (budgets.isEmpty()) return emptyMap()
        val rolloverBudgets = Budgets
            .selectAll().where {
                (Budgets.rollover eq true) and
                (Budgets.categoryId inList budgets.map { it.categoryId.toInt() })
            }
            .map { it.toDomain() }
            .associateBy { Triple(it.categoryId, it.year, it.month) }
        if (rolloverBudgets.isEmpty()) return emptyMap()

        return budgets.associate { budget ->
            val chain = ArrayList<Budget>()
            var (y, m) = previousMonth(budget.year, budget.month)
            while (true) {
                val previous = rolloverBudgets[Triple(budget.categoryId, y, m)] ?: break
                chain.add(previous)
                previousMonth(y, m).let { (py, pm) -> y = py; m = pm }
            }
            budget.categoryId to chain.asReversed()
        }
    }

    /**
     * Each category's parent for budgets, by id. A transfer category under a parent that isn't one
     * has none: moving money is not spending, so it doesn't use up the parent's budget.
     */
    private fun budgetParents(categoryRows: List<ResultRow>): Map<Long, Long?> {
        val transfer = CategoryType.TRANSFER.name
        val typeOf = categoryRows.associate { it[Categories.id].value to it[Categories.type] }
        return categoryRows.associate { row ->
            val parent = row[Categories.parentId]?.value
            row[Categories.id].value.toLong() to
                parent?.takeUnless { row[Categories.type] == transfer && typeOf[it] != transfer }?.toLong()
        }
    }

    private fun nextMonth(year: Int, month: Int): Pair<Int, Int> =
        if (month == 12) (year + 1) to 1 else year to (month + 1)

    private fun previousMonth(year: Int, month: Int): Pair<Int, Int> =
        if (month == 1) (year - 1) to 12 else year to (month - 1)

    /** [categoryId] followed by its parent, grandparent, ... (stops on a cycle). */
    private fun selfAndAncestors(categoryId: Long, parentOf: Map<Long, Long?>): List<Long> {
        val chain = mutableListOf(categoryId)
        var current = parentOf[categoryId]
        while (current != null && current !in chain) {
            chain.add(current)
            current = parentOf[current]
        }
        return chain
    }

    // Loads split items for the given transaction ids, keyed by transaction id, within the caller's
    // existing transaction block. Transactions with no splits are simply absent from the map.
    private fun loadSplits(transactionIds: List<Long>): Map<Long, List<SplitItem>> = loadSplitItems(transactionIds)

    private fun ResultRow.toAnnualDomain(): AnnualBudget = AnnualBudget(
        id = this[AnnualBudgets.id].value.toLong(),
        categoryId = this[AnnualBudgets.categoryId].value.toLong(),
        year = this[AnnualBudgets.year],
        amount = this[AnnualBudgets.amount]
    )

    private fun ResultRow.toDomain(): Budget {
        return Budget(
            id = this[Budgets.id].value.toLong(),
            categoryId = this[Budgets.categoryId].value.toLong(),
            amount = this[Budgets.amount],
            year = this[Budgets.year],
            month = this[Budgets.month],
            rollover = this[Budgets.rollover]
        )
    }
}
