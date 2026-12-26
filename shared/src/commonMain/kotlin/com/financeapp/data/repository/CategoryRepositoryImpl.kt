package com.financeapp.data.repository

import com.financeapp.db.schema.AnnualBudgets
import com.financeapp.db.schema.Budgets
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.PayeeAliases
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionTemplates
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.CategoryUsage
import com.financeapp.domain.repository.CategoryRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class CategoryRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // Called after a rename, change or delete, so views that show or reference categories (the
    // register, schedules, templates, payee defaults) refresh instead of going stale (M18). Wired in Koin.
    private val onTransactionsChanged: () -> Unit = {}
) : CategoryRepository {

    // Trigger for reactive category updates
    private val categoryRefreshTrigger = MutableStateFlow(0L)

    override fun notifyCategoriesChanged() {
        categoryRefreshTrigger.value += 1
    }

    // Recorded in the SchemaMigration table so it travels with the database (and its backups).
    override suspend fun defaultsSeeded(): Boolean = withContext(ioDispatcher) {
        transaction(database) {
            com.financeapp.db.schema.SchemaMigrations.selectAll()
                .where { com.financeapp.db.schema.SchemaMigrations.name eq DEFAULTS_SEEDED }
                .any()
        }
    }

    override suspend fun markDefaultsSeeded() = withContext(ioDispatcher) {
        transaction(database) {
            val m = com.financeapp.db.schema.SchemaMigrations
            if (m.selectAll().where { m.name eq DEFAULTS_SEEDED }.empty()) {
                m.insert {
                    it[m.name] = DEFAULTS_SEEDED
                    it[m.appliedAt] = Clock.System.now().toEpochMilliseconds()
                }
            }
        }
        Unit
    }

    override fun getAllCategories(): Flow<List<Category>> =
        categoryRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Categories.selectAll()
                        .orderBy(Categories.type to SortOrder.ASC, Categories.name to SortOrder.ASC)
                        .map { it.toDomain() }
                }
            }
        }

    override fun getCategoriesByType(type: CategoryType): Flow<List<Category>> =
        categoryRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Categories.selectAll().where { Categories.type eq type.name }
                        .orderBy(Categories.name to SortOrder.ASC)
                        .map { it.toDomain() }
                }
            }
        }

    override suspend fun getCategoryById(id: Long): Category? = withContext(ioDispatcher) {
        transaction(database) {
            Categories.selectAll().where { Categories.id eq id.toInt() }
                .singleOrNull()
                ?.toDomain()
        }
    }

    override suspend fun insertCategory(category: Category): Long = withContext(ioDispatcher) {
        val id = transaction(database) {
            Categories.insert {
                it[name] = category.name
                it[parentId] = category.parentId?.toInt()
                it[type] = category.type.name
                it[icon] = category.icon
                it[color] = category.color
                it[isTaxRelated] = category.isTaxRelated
            }[Categories.id].value.toLong()
        }
        notifyCategoriesChanged()
        id
    }

    override suspend fun updateCategory(category: Category): Unit = withContext(ioDispatcher) {
        transaction(database) {
            Categories.update({ Categories.id eq category.id.toInt() }) {
                it[name] = category.name
                it[parentId] = category.parentId?.toInt()
                it[type] = category.type.name
                it[icon] = category.icon
                it[color] = category.color
                it[isTaxRelated] = category.isTaxRelated
            }
        }
        notifyCategoriesChanged()
        onTransactionsChanged()
    }

    override suspend fun getCategoryUsage(id: Long): CategoryUsage = withContext(ioDispatcher) {
        val cid = id.toInt()
        transaction(database) {
            CategoryUsage(
                transactions = Transactions.selectAll().where { Transactions.categoryId eq cid }.count().toInt(),
                splits = SplitItems.selectAll().where { SplitItems.categoryId eq cid }.count().toInt(),
                budgets = Budgets.selectAll().where { Budgets.categoryId eq cid }.count().toInt() +
                    AnnualBudgets.selectAll().where { AnnualBudgets.categoryId eq cid }.count().toInt(),
                schedules = ScheduledTransactions.selectAll().where { ScheduledTransactions.categoryId eq cid }.count().toInt(),
                templates = TransactionTemplates.selectAll().where { TransactionTemplates.categoryId eq cid }.count().toInt(),
                payeeDefaults = Payees.selectAll().where { Payees.defaultCategoryId eq cid }.count().toInt(),
                subcategories = Categories.selectAll().where { Categories.parentId eq cid }.count().toInt()
            )
        }
    }

    override suspend fun deleteCategory(id: Long): Unit = deleteCategory(id, reassignTo = null)

    override suspend fun deleteCategory(id: Long, reassignTo: Long?): Unit = withContext(ioDispatcher) {
        require(reassignTo != id) { "cannot reassign a category to itself" }
        val cid = id.toInt()
        val target = reassignTo?.toInt()
        // One DB transaction: a failure part-way (e.g. the target vanished) leaves everything as it was.
        transaction(database) {
            if (target != null) {
                requireNotNull(Categories.selectAll().where { Categories.id eq target }.singleOrNull()) {
                    "category $reassignTo does not exist"
                }
            }

            // Read before the tree changes below.
            val nesting = if (target == null) Nesting.NONE else nestingOf(cid, target)

            // Subcategories survive as top-level categories
            Categories.update({ Categories.parentId eq cid }) { it[parentId] = null }

            Transactions.update({ Transactions.categoryId eq cid }) { it[categoryId] = target }
            SplitItems.update({ SplitItems.categoryId eq cid }) { it[categoryId] = target }
            Payees.update({ Payees.defaultCategoryId eq cid }) { it[defaultCategoryId] = target }
            ScheduledTransactions.update({ ScheduledTransactions.categoryId eq cid }) { it[categoryId] = target }
            TransactionTemplates.update({ TransactionTemplates.categoryId eq cid }) { it[categoryId] = target }
            PayeeAliases.update({ PayeeAliases.preferredCategoryId eq cid }) { it[preferredCategoryId] = target }

            if (target != null) moveBudgets(cid, target, nesting)
            Budgets.deleteWhere { Budgets.categoryId eq cid }
            AnnualBudgets.deleteWhere { AnnualBudgets.categoryId eq cid }

            Categories.deleteWhere { Categories.id eq cid }
        }
        notifyCategoriesChanged()
        onTransactionsChanged()
    }

    /** How a deleted category relates to the one its items move to. */
    private enum class Nesting { NONE, TARGET_IS_ANCESTOR, TARGET_IS_DESCENDANT }

    private fun nestingOf(deleted: Int, target: Int): Nesting {
        val parentOf = Categories.select(Categories.id, Categories.parentId)
            .associate { it[Categories.id].value to it[Categories.parentId]?.value }
        fun isAncestor(ancestor: Int, of: Int): Boolean {
            val seen = mutableSetOf(of)
            var current = parentOf[of]
            while (current != null && seen.add(current)) {
                if (current == ancestor) return true
                current = parentOf[current]
            }
            return false
        }
        return when {
            isAncestor(target, deleted) -> Nesting.TARGET_IS_ANCESTOR
            isAncestor(deleted, target) -> Nesting.TARGET_IS_DESCENDANT
            else -> Nesting.NONE
        }
    }

    /**
     * Moves [from]'s budgets to [to]. Where both have one for the same period the amounts are added,
     * unless one category contains the other: a parent's budget already covers its subcategories, so
     * the parent's amount stands. A category is budgeted by month or by year, never both in one year
     * (TODO 4.6), so budgets of the other kind are converted to [to]'s: months are totalled into its
     * annual amount, and an annual amount is spread over the twelve months. Call inside a DB transaction.
     */
    private fun moveBudgets(from: Int, to: Int, nesting: Nesting) {
        fun combined(existing: Long, moved: Long) = when (nesting) {
            Nesting.NONE -> existing + moved
            Nesting.TARGET_IS_ANCESTOR -> existing
            Nesting.TARGET_IS_DESCENDANT -> maxOf(existing, moved)
        }

        fun addToMonth(y: Int, m: Int, moved: Long, rolls: Boolean) {
            val existing = Budgets.selectAll().where {
                (Budgets.categoryId eq to) and (Budgets.year eq y) and (Budgets.month eq m)
            }.singleOrNull()
            if (existing == null) {
                Budgets.insert {
                    it[categoryId] = to
                    it[amount] = moved
                    it[year] = y
                    it[month] = m
                    it[rollover] = rolls
                }
            } else {
                Budgets.update({ Budgets.id eq existing[Budgets.id] }) { it[amount] = combined(existing[Budgets.amount], moved) }
            }
        }

        fun annualOfTarget(y: Int) = AnnualBudgets.selectAll().where {
            (AnnualBudgets.categoryId eq to) and (AnnualBudgets.year eq y)
        }.singleOrNull()

        fun addToYear(existing: ResultRow, moved: Long) {
            AnnualBudgets.update({ AnnualBudgets.id eq existing[AnnualBudgets.id] }) {
                it[amount] = combined(existing[AnnualBudgets.amount], moved)
            }
        }

        Budgets.selectAll().where { Budgets.categoryId eq from }.toList().groupBy { it[Budgets.year] }.forEach { (y, rows) ->
            val annual = annualOfTarget(y)
            if (annual != null) {
                addToYear(annual, rows.sumOf { it[Budgets.amount] })
            } else {
                rows.forEach { addToMonth(y, it[Budgets.month], it[Budgets.amount], it[Budgets.rollover]) }
            }
        }

        AnnualBudgets.selectAll().where { AnnualBudgets.categoryId eq from }.toList().forEach { row ->
            val y = row[AnnualBudgets.year]
            val annual = annualOfTarget(y)
            val targetIsMonthly = Budgets.selectAll().where { (Budgets.categoryId eq to) and (Budgets.year eq y) }.any()
            when {
                annual != null -> addToYear(annual, row[AnnualBudgets.amount])
                targetIsMonthly -> {
                    val share = row[AnnualBudgets.amount] / 12
                    val leftover = row[AnnualBudgets.amount] % 12 // cents, one each to the first months
                    for (m in 1..12) addToMonth(y, m, share + if (m <= leftover) 1 else 0, rolls = false)
                }
                else -> AnnualBudgets.update({ AnnualBudgets.id eq row[AnnualBudgets.id] }) { it[categoryId] = to }
            }
        }
    }

    private fun ResultRow.toDomain(): Category {
        return Category(
            id = this[Categories.id].value.toLong(),
            name = this[Categories.name],
            parentId = this[Categories.parentId]?.value?.toLong(),
            type = CategoryType.valueOf(this[Categories.type]),
            icon = this[Categories.icon],
            color = this[Categories.color],
            isTaxRelated = this[Categories.isTaxRelated]
        )
    }

    private companion object {
        /** Marks that the default categories were seeded (TODO 0.52). */
        const val DEFAULTS_SEEDED = "default-categories-seeded"
    }
}
