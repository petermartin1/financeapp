package com.financeapp.db

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.DetectedSubscriptions
import com.financeapp.db.schema.PayeeAliases
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.db.schema.TransactionTemplates
import com.financeapp.db.schema.Transactions
import com.financeapp.test.createTestDatabase
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TODO 0.34: payee names become unique ignoring case, merging existing case-variant payees safely. */
class PayeeNameUniqueMigrationTest {

    private class Legacy(val db: Database, val netflix: Int, val upper: Int, val spaced: Int, val hulu: Int, val category: Int)

    private fun legacyDatabase(): Legacy {
        val db = createTestDatabase()
        return transaction(db) {
            SchemaUtils.create(SchemaMigrations)
            val account = Accounts.insert {
                it[name] = "Checking"; it[type] = "CHECKING"; it[createdAt] = 0L; it[updatedAt] = 0L
            }[Accounts.id].value
            val category = Categories.insert { it[name] = "Streaming"; it[type] = "EXPENSE" }[Categories.id].value
            fun payee(n: String, cat: Int? = null) = Payees.insert {
                it[name] = n; it[defaultCategoryId] = cat
            }[Payees.id].value
            val netflix = payee("Netflix")
            val upper = payee("NETFLIX", category)
            val spaced = payee(" netflix ")
            val hulu = payee("Hulu")
            listOf(netflix, upper, spaced, hulu).forEach { p ->
                Transactions.insert {
                    it[accountId] = account; it[date] = 0L; it[amount] = -1599L; it[payeeId] = p
                    it[createdAt] = 0L; it[updatedAt] = 0L
                }
            }
            ScheduledTransactions.insert {
                it[accountId] = account; it[payeeId] = upper; it[amount] = -1599L; it[frequency] = "MONTHLY"
                it[nextDate] = 0L
            }
            TransactionTemplates.insert {
                it[name] = "Netflix"; it[payeeId] = spaced; it[amount] = -1599L; it[createdAt] = 0L; it[updatedAt] = 0L
            }
            PayeeAliases.insert {
                it[aliasName] = "netflix.com"; it[canonicalPayeeId] = upper; it[matchType] = "MANUAL"; it[createdAt] = 0L
            }
            Legacy(db, netflix, upper, spaced, hulu, category)
        }
    }

    @Test
    fun `case variants are merged into the oldest payee, with every reference repointed`() {
        val l = legacyDatabase()

        assertTrue(PayeeNameUniqueMigration.run(l.db))

        transaction(l.db) {
            val payees = Payees.selectAll().orderBy(Payees.id, SortOrder.ASC).toList()
            assertEquals(listOf(l.netflix, l.hulu), payees.map { it[Payees.id].value })
            assertEquals("Netflix", payees[0][Payees.name])
            assertEquals(l.category, payees[0][Payees.defaultCategoryId]?.value, "kept payee adopts a merged default category")
            assertEquals(
                listOf(l.netflix, l.netflix, l.netflix, l.hulu),
                Transactions.selectAll().orderBy(Transactions.id, SortOrder.ASC).map { it[Transactions.payeeId]?.value }
            )
            assertEquals(l.netflix, ScheduledTransactions.selectAll().single()[ScheduledTransactions.payeeId]?.value)
            assertEquals(l.netflix, TransactionTemplates.selectAll().single()[TransactionTemplates.payeeId]?.value)
            assertEquals(l.netflix, PayeeAliases.selectAll().single()[PayeeAliases.canonicalPayeeId].value)
            assertTrue(DetectedSubscriptions.selectAll().empty())
        }

        // The backstop is now in place.
        val again = runCatching { transaction(l.db) { Payees.insert { it[name] = "  HULU" } } }
        assertTrue(again.isFailure, "case-variant payee accepted after migration")
    }

    @Test
    fun `it runs once`() {
        val l = legacyDatabase()
        assertTrue(PayeeNameUniqueMigration.run(l.db))
        assertFalse(PayeeNameUniqueMigration.run(l.db))
    }
}
