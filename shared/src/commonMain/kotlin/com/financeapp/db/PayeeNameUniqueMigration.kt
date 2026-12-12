package com.financeapp.db

import com.financeapp.data.repository.mergePayeeRows
import com.financeapp.data.repository.payeeNameKey
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.SchemaMigrations
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

/**
 * One-time migration (TODO 0.34): payee names become unique ignoring case and surrounding spaces.
 * The old index was case-sensitive, so a database may hold "Netflix" and "NETFLIX" as two payees.
 * Those are merged first: within each group the lowest id is kept, every reference to the others
 * (transactions, schedules, templates, aliases, detected subscriptions) is repointed to it, and the
 * kept payee adopts a default category from a merged one if it had none. Then a generated
 * LOWER(TRIM(name)) column with a unique constraint backstops it. All in one transaction; recorded
 * in [SchemaMigrations].
 */
object PayeeNameUniqueMigration {
    const val NAME = "2026-12-payee-name-unique-ignore-case"
    const val KEY_COLUMN = "name_key"
    const val INDEX_NAME = "uq_payee_name_key"

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        Payees.select(Payees.id, Payees.name, Payees.defaultCategoryId)
            .orderBy(Payees.id, SortOrder.ASC)
            .toList()
            .groupBy { payeeNameKey(it[Payees.name]) }
            .values
            .filter { it.size > 1 }
            .forEach { group ->
                val keep = group.first()
                val keepId = keep[Payees.id].value
                val duplicates = group.drop(1)
                if (keep[Payees.defaultCategoryId] == null) {
                    duplicates.firstNotNullOfOrNull { it[Payees.defaultCategoryId] }?.let { category ->
                        Payees.update({ Payees.id eq keepId }) { it[defaultCategoryId] = category }
                    }
                }
                duplicates.forEach { mergePayeeRows(it[Payees.id].value, keepId) }
            }

        // identity() quotes names the way Exposed created them, whatever the H2 mode.
        exec(
            "ALTER TABLE ${identity(Payees)} ADD COLUMN IF NOT EXISTS $KEY_COLUMN VARCHAR(255) " +
                "GENERATED ALWAYS AS (LOWER(TRIM(${identity(Payees.name)})))"
        )
        exec("ALTER TABLE ${identity(Payees)} ADD CONSTRAINT IF NOT EXISTS $INDEX_NAME UNIQUE ($KEY_COLUMN)")

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }
}
