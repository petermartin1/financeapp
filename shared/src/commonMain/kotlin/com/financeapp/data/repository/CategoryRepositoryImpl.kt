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
    // Called after writes that rewrite transaction rows (delete/merge), so transaction-derived
    // views refresh instead of showing stale names/categories (M18). Wired to
    // TransactionRepository.notifyTransactionsChanged in Koin.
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

            // Subcategories survive as top-level categories
            Categories.update({ Categories.parentId eq cid }) { it[parentId] = null }

            Transactions.update({ Transactions.categoryId eq cid }) { it[categoryId] = target }
            SplitItems.update({ SplitItems.categoryId eq cid }) { it[categoryId] = target }
            Payees.update({ Payees.defaultCategoryId eq cid }) { it[defaultCategoryId] = target }
            ScheduledTransactions.update({ ScheduledTransactions.categoryId eq cid }) { it[categoryId] = target }
            TransactionTemplates.update({ TransactionTemplates.categoryId eq cid }) { it[categoryId] = target }
            PayeeAliases.update({ PayeeAliases.preferredCategoryId eq cid }) { it[preferredCategoryId] = target }

            if (target != null) {
                // Move budgets; where the target already has that month, add the amounts together
                // (unique index on category/year/month).
                Budgets.selectAll().where { Budgets.categoryId eq cid }.toList().forEach { row ->
                    val year = row[Budgets.year]
                    val month = row[Budgets.month]
                    val existing = Budgets.selectAll().where {
                        (Budgets.categoryId eq target) and (Budgets.year eq year) and (Budgets.month eq month)
                    }.singleOrNull()
                    if (existing == null) {
                        Budgets.update({ Budgets.id eq row[Budgets.id] }) { it[categoryId] = target }
                    } else {
                        Budgets.update({ Budgets.id eq existing[Budgets.id] }) {
                            it[amount] = existing[Budgets.amount] + row[Budgets.amount]
                        }
                    }
                }
            }
            Budgets.deleteWhere { Budgets.categoryId eq cid }

            if (target != null) {
                // Annual budgets (TODO 4.6) move the same way: added to the target's annual amount
                // for that year when it has one (unique index on category/year).
                AnnualBudgets.selectAll().where { AnnualBudgets.categoryId eq cid }.toList().forEach { row ->
                    val existing = AnnualBudgets.selectAll().where {
                        (AnnualBudgets.categoryId eq target) and (AnnualBudgets.year eq row[AnnualBudgets.year])
                    }.singleOrNull()
                    if (existing == null) {
                        AnnualBudgets.update({ AnnualBudgets.id eq row[AnnualBudgets.id] }) { it[categoryId] = target }
                    } else {
                        AnnualBudgets.update({ AnnualBudgets.id eq existing[AnnualBudgets.id] }) {
                            it[amount] = existing[AnnualBudgets.amount] + row[AnnualBudgets.amount]
                        }
                    }
                }
            }
            AnnualBudgets.deleteWhere { AnnualBudgets.categoryId eq cid }

            Categories.deleteWhere { Categories.id eq cid }
        }
        notifyCategoriesChanged()
        onTransactionsChanged()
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
