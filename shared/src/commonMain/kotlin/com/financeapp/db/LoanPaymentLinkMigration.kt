package com.financeapp.db

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.AccountType
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

/**
 * One-time migration: links the interest and escrow rows of loan payments recorded before
 * [Transactions.loanPaymentId] existed to their payment. A payment's rows were written together, so
 * they share one creation timestamp in the loan account and still carry the memos they were given.
 * Rows that don't match exactly (say, a memo the user edited) stay unlinked and are deleted by hand
 * as before. Runs once, recorded in [SchemaMigrations]. Expects the loan_payment_id column to exist.
 */
object LoanPaymentLinkMigration {
    const val NAME = "2026-12-loan-payment-links"

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        val loanIds = Accounts.select(Accounts.id).where { Accounts.type eq AccountType.LOAN.name }.map { it[Accounts.id].value }
        for (loanId in loanIds) {
            val rows = Transactions.select(Transactions.id, Transactions.amount, Transactions.memo, Transactions.createdAt)
                .where { (Transactions.accountId eq loanId) and Transactions.importId.isNull() }
                .toList()
            for (written in rows.groupBy { it[Transactions.createdAt] }.values) {
                val payment = written.singleOrNull {
                    it[Transactions.amount] > 0 && it[Transactions.memo].orEmpty().startsWith("Loan payment from ")
                } ?: continue
                val charges = written.filter { it[Transactions.amount] < 0 && it[Transactions.memo] in CHARGE_MEMOS }
                    .map { it[Transactions.id].value }
                Transactions.update({ (Transactions.id inList charges) and Transactions.transferId.isNull() }) {
                    it[loanPaymentId] = payment[Transactions.id].value
                }
            }
        }

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }

    private val CHARGE_MEMOS = setOf("Interest", "Escrow")
}
