package com.financeapp.db

import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.SchemaMigrations
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

/**
 * One-time migration (TODO 0.44b): lots made from a holding recorded before lots existed were
 * dated the day they were made, since there was no purchase date to use. Those lots, recognised by
 * the purpose and note they were given and still unchanged, are flagged purchase date unknown, and
 * so are sales drawn from them (sales recorded before lot notes were kept have only the purpose).
 * Runs once, recorded in [SchemaMigrations], so a flag the user clears by entering the date stays
 * cleared. Expects the purchase_date_unknown columns to exist.
 */
object LotDateUnknownMigration {
    const val NAME = "2026-12-lot-purchase-date-unknown"

    /** The purpose and note a lot made from a legacy holding was given. */
    const val MIGRATED_PURPOSE = "Migrated lot"
    const val MIGRATED_NOTES = "Auto-created from legacy holding data"

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        HoldingLots.update({ (HoldingLots.purpose eq MIGRATED_PURPOSE) and (HoldingLots.notes eq MIGRATED_NOTES) }) {
            it[dateUnknown] = true
        }
        LotSales.update({
            (LotSales.lotPurpose eq MIGRATED_PURPOSE) and ((LotSales.lotNotes eq MIGRATED_NOTES) or LotSales.lotNotes.isNull())
        }) {
            it[dateUnknown] = true
        }

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }
}
