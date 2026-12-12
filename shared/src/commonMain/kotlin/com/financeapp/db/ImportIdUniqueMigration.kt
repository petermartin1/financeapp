package com.financeapp.db

import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.Transactions
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

/**
 * One-time migration (TODO 0.18): adds the unique (account, import id) index that backstops import
 * dedup. Databases from before it may already hold the same import id twice in one account (a file
 * import that raced a sync, or a file repeating a FITID), which would make the index fail. So
 * first, within each account, the earliest row keeps its import id and each later copy gets a
 * suffixed id ("<id>#dup<rowId>"): no rows are deleted or changed otherwise, and re-importing
 * the file still dedups against the kept row. Recorded in [SchemaMigrations].
 */
object ImportIdUniqueMigration {
    const val NAME = "2026-12-transaction-import-id-unique"
    const val INDEX_NAME = "uq_transaction_account_import"
    private const val MAX_IMPORT_ID_LENGTH = 255

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        val seen = mutableSetOf<Pair<Int, String>>()
        Transactions.select(Transactions.id, Transactions.accountId, Transactions.importId)
            .where { Transactions.importId.isNotNull() }
            .orderBy(Transactions.id, SortOrder.ASC)
            .toList()
            .forEach { row ->
                val id = row[Transactions.id].value
                val importId = row[Transactions.importId] ?: return@forEach
                if (seen.add(row[Transactions.accountId].value to importId)) return@forEach
                val suffix = "#dup$id"
                val renamed = importId.take(MAX_IMPORT_ID_LENGTH - suffix.length) + suffix
                Transactions.update({ Transactions.id eq id }) { it[Transactions.importId] = renamed }
            }

        // The same unique constraint Exposed declares for new databases (Transactions' init);
        // identity() quotes names the way Exposed created them, whatever the H2 mode.
        exec(
            "ALTER TABLE ${identity(Transactions)} ADD CONSTRAINT IF NOT EXISTS $INDEX_NAME " +
                "UNIQUE (${identity(Transactions.accountId)}, ${identity(Transactions.importId)})"
        )

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }
}
