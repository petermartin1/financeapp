package com.financeapp.db

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.test.createTestDatabase
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TODO 0.44b: lots made from legacy holdings before the "purchase date unknown" flag existed are
 * recognised by their purpose and note and flagged once, together with sales drawn from them.
 */
class LotDateUnknownMigrationTest {

    private fun database(): Database = createTestDatabase().also { db -> transaction(db) { SchemaUtils.create(SchemaMigrations) } }

    private fun Database.lot(purpose: String?, notes: String?): Int = transaction(this) {
        val account = Accounts.insert {
            it[name] = "Brokerage"; it[type] = "INVESTMENT"; it[createdAt] = 0L; it[updatedAt] = 0L
        }[Accounts.id].value
        val holding = Holdings.insert {
            it[accountId] = account; it[symbol] = "VTI"; it[name] = null; it[shares] = 1.0; it[costBasis] = 100L
        }[Holdings.id].value
        HoldingLots.insert {
            it[holdingId] = holding; it[acquiredDate] = 0L; it[this.purpose] = purpose
            it[shares] = 1.0; it[costBasis] = 100L; it[this.notes] = notes
        }[HoldingLots.id].value
    }

    private fun Database.sale(purpose: String?, notes: String?): Int = transaction(this) {
        val account = Accounts.insert {
            it[name] = "Brokerage"; it[type] = "INVESTMENT"; it[createdAt] = 0L; it[updatedAt] = 0L
        }[Accounts.id].value
        LotSales.insert {
            it[accountId] = account; it[symbol] = "VTI"; it[acquiredDate] = 0L; it[saleDate] = 0L
            it[shares] = 1.0; it[costBasis] = 100L; it[proceeds] = 90L; it[lotPurpose] = purpose; it[lotNotes] = notes
        }[LotSales.id].value
    }

    private fun Database.lotFlag(id: Int) = transaction(this) {
        HoldingLots.selectAll().where { HoldingLots.id eq id }.single()[HoldingLots.dateUnknown]
    }

    private fun Database.saleFlag(id: Int) = transaction(this) {
        LotSales.selectAll().where { LotSales.id eq id }.single()[LotSales.dateUnknown]
    }

    @Test
    fun `flags lots that were made from legacy holdings and nothing else`() {
        val db = database()
        val migrated = db.lot(LotDateUnknownMigration.MIGRATED_PURPOSE, LotDateUnknownMigration.MIGRATED_NOTES)
        val ordinary = db.lot("Roth", null)
        val renamed = db.lot("My first buy", LotDateUnknownMigration.MIGRATED_NOTES)
        val noteEdited = db.lot(LotDateUnknownMigration.MIGRATED_PURPOSE, "Bought in 2011")

        assertTrue(LotDateUnknownMigration.run(db))

        assertTrue(db.lotFlag(migrated))
        assertFalse(db.lotFlag(ordinary))
        assertFalse(db.lotFlag(renamed), "a lot the user relabelled may have had its date fixed")
        assertFalse(db.lotFlag(noteEdited), "a lot the user annotated may have had its date fixed")
    }

    @Test
    fun `flags sales drawn from such lots, including ones recorded before lot notes were kept`() {
        val db = database()
        val withNotes = db.sale(LotDateUnknownMigration.MIGRATED_PURPOSE, LotDateUnknownMigration.MIGRATED_NOTES)
        val beforeNotes = db.sale(LotDateUnknownMigration.MIGRATED_PURPOSE, null)
        val ordinary = db.sale("Roth", null)
        val otherNotes = db.sale(LotDateUnknownMigration.MIGRATED_PURPOSE, "Bought in 2011")

        LotDateUnknownMigration.run(db)

        assertTrue(db.saleFlag(withNotes))
        assertTrue(db.saleFlag(beforeNotes))
        assertFalse(db.saleFlag(ordinary))
        assertFalse(db.saleFlag(otherNotes))
    }

    @Test
    fun `runs only once, so a flag the user cleared stays cleared`() {
        val db = database()
        val migrated = db.lot(LotDateUnknownMigration.MIGRATED_PURPOSE, LotDateUnknownMigration.MIGRATED_NOTES)
        assertTrue(LotDateUnknownMigration.run(db))
        transaction(db) { HoldingLots.update({ HoldingLots.id eq migrated }) { it[dateUnknown] = false } }

        assertFalse(LotDateUnknownMigration.run(db))

        assertFalse(db.lotFlag(migrated))
        assertEquals(1, transaction(db) {
            SchemaMigrations.selectAll().where { SchemaMigrations.name eq LotDateUnknownMigration.NAME }.count()
        })
    }
}
