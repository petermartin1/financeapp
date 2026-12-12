package com.financeapp.db

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.Transactions
import com.financeapp.test.createTestDatabase
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TODO 0.18: the unique (account, import id) index is added safely to databases that already hold duplicates. */
class ImportIdUniqueMigrationTest {

    private fun legacyDatabaseWithDuplicates() = createTestDatabase().also { db ->
        transaction(db) {
            SchemaUtils.create(SchemaMigrations)
            // An older database has no unique index, so duplicates could get in.
            exec("ALTER TABLE ${Transactions.tableName} DROP CONSTRAINT IF EXISTS ${ImportIdUniqueMigration.INDEX_NAME}")
            val a = Accounts.insert {
                it[name] = "Checking"; it[type] = "CHECKING"; it[createdAt] = 0L; it[updatedAt] = 0L
            }[Accounts.id].value
            val b = Accounts.insert {
                it[name] = "Savings"; it[type] = "SAVINGS"; it[createdAt] = 0L; it[updatedAt] = 0L
            }[Accounts.id].value
            fun row(account: Int, importId: String?) = Transactions.insert {
                it[accountId] = account; it[date] = 0L; it[amount] = -100L; it[Transactions.importId] = importId
                it[createdAt] = 0L; it[updatedAt] = 0L
            }
            row(a, "F1"); row(a, "F1"); row(a, "F1")
            row(b, "F1")
            row(a, null); row(a, null)
            row(a, "X".repeat(255)); row(a, "X".repeat(255))
        }
    }

    private fun importIds(db: org.jetbrains.exposed.v1.jdbc.Database) = transaction(db) {
        Transactions.selectAll().orderBy(Transactions.id, SortOrder.ASC).map { it[Transactions.importId] }
    }

    @Test
    fun `duplicates are renamed apart, keeping the first, so the index can be created`() {
        val db = legacyDatabaseWithDuplicates()

        assertTrue(ImportIdUniqueMigration.run(db))

        val ids = importIds(db)
        assertEquals(8, ids.size, "no rows are deleted")
        assertEquals("F1", ids[0])
        assertTrue(ids[1]!!.startsWith("F1") && ids[1] != "F1")
        assertTrue(ids[2]!!.startsWith("F1") && ids[2] != "F1" && ids[2] != ids[1])
        assertEquals("F1", ids[3], "the same id in another account is left alone")
        assertEquals(listOf<String?>(null, null), ids.subList(4, 6))
        assertEquals("X".repeat(255), ids[6])
        assertTrue(ids[7]!!.length <= 255 && ids[7] != ids[6])

        // The backstop is now in place.
        val again = runCatching {
            transaction(db) {
                Transactions.insert {
                    it[accountId] = 1; it[date] = 0L; it[amount] = -100L; it[importId] = "F1"
                    it[createdAt] = 0L; it[updatedAt] = 0L
                }
            }
        }
        assertTrue(again.isFailure, "duplicate import id accepted after migration")
    }

    @Test
    fun `it runs once`() {
        val db = legacyDatabaseWithDuplicates()
        assertTrue(ImportIdUniqueMigration.run(db))
        assertFalse(ImportIdUniqueMigration.run(db))
    }
}
