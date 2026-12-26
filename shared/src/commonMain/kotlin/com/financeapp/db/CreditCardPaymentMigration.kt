package com.financeapp.db

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.domain.model.CategoryType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

/**
 * One-time migration: the built-in "Credit Card Payment" category was an expense under "Debt
 * Payments", so paying a tracked card counted its purchases as spending twice. It becomes a
 * transfer category. A transfer category can't sit under an expense parent (reports roll children
 * into their parent), so it also moves to the top level; any subcategory of its own moves up to
 * "Debt Payments" and stays an expense. Same category id, so its transactions, budgets, schedules
 * and templates keep it. Categories of the same name elsewhere are the user's and are left alone.
 * Recorded in [SchemaMigrations].
 */
object CreditCardPaymentMigration {
    const val NAME = "2026-12-credit-card-payment-transfer"

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        val expense = CategoryType.EXPENSE.name
        val debtPayments = Categories.select(Categories.id)
            .where { (Categories.name eq "Debt Payments") and (Categories.type eq expense) and Categories.parentId.isNull() }
            .map { it[Categories.id] }
        Categories.select(Categories.id, Categories.parentId)
            .where {
                (Categories.name eq "Credit Card Payment") and (Categories.type eq expense) and
                    (Categories.parentId inList debtPayments)
            }
            .toList()
            .forEach { row ->
                Categories.update({ Categories.parentId eq row[Categories.id] }) { it[parentId] = row[Categories.parentId] }
                Categories.update({ Categories.id eq row[Categories.id] }) {
                    it[type] = CategoryType.TRANSFER.name
                    it[parentId] = null
                }
            }

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }
}
