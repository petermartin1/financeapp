package com.financeapp.db

import com.financeapp.db.schema.DividendEvents
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.ReconciliationSessions
import com.financeapp.db.schema.SavingsGoals
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * One-time migration (TODO 0.10): calendar dates used to be stored as *local* midnight in the
 * computer's zone; they are now stored as UTC midnight of the same date (see
 * [com.financeapp.domain.time.toStoredMillis]). Each old value is read in [writtenIn] — the zone
 * the data was written in, best known as the current zone at upgrade — and rewritten as UTC
 * midnight of that local date. Recorded in [SchemaMigrations], so it runs exactly once per
 * database (re-running the conversion would shift dates west of UTC back a day).
 */
object CalendarDateMigration {
    const val NAME = "2026-12-calendar-dates-utc-midnight"

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database, writtenIn: TimeZone = TimeZone.currentSystemDefault()): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        fun convert(millis: Long): Long =
            Instant.fromEpochMilliseconds(millis).toLocalDateTime(writtenIn).date.toStoredMillis()

        fun <T : IntIdTable> T.migrate(column: Column<Long>) {
            select(id, column).toList().forEach { row ->
                val old = row[column]
                val new = convert(old)
                if (new != old) update({ id eq row[id] }) { it[column] = new }
            }
        }

        fun <T : IntIdTable> T.migrateNullable(column: Column<Long?>) {
            select(id, column).toList().forEach { row ->
                val old = row[column] ?: return@forEach
                val new = convert(old)
                if (new != old) update({ id eq row[id] }) { it[column] = new }
            }
        }

        Transactions.migrate(Transactions.date)
        ReconciliationSessions.migrate(ReconciliationSessions.statementDate)
        HoldingLots.migrate(HoldingLots.acquiredDate)
        DividendEvents.migrate(DividendEvents.paymentDate)
        SavingsGoals.migrateNullable(SavingsGoals.deadline)

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }
}
