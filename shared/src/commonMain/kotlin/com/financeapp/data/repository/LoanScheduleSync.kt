package com.financeapp.data.repository

import com.financeapp.db.schema.LoanRateChanges
import com.financeapp.db.schema.LoanTermsTable
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.domain.loans.Amortization
import com.financeapp.domain.loans.RateChange
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*

/** The loan's adjustable-rate changes. Call inside a transaction. */
internal fun loadRateChanges(loanAccountId: Int): List<RateChange> =
    LoanRateChanges.selectAll().where { LoanRateChanges.accountId eq loanAccountId }.map {
        RateChange(
            it[LoanRateChanges.effectiveDate].toCalendarDate(),
            it[LoanRateChanges.annualRateMilliPercent],
            it[LoanRateChanges.monthlyPayment]
        )
    }

/**
 * Keeps the schedule paying this loan in step with its terms and rate changes, so forecasts and bill
 * alerts are right: the amount is the total payment in effect on its next date, and a new payment day
 * moves that date within its month. Call inside a transaction whenever any of those change.
 */
internal fun syncLoanSchedule(loanAccountId: Int) {
    val terms = LoanTermsTable.selectAll().where { LoanTermsTable.accountId eq loanAccountId }.singleOrNull() ?: return
    val day = terms[LoanTermsTable.paymentDay]
    val changes = loadRateChanges(loanAccountId)
    for (row in ScheduledTransactions.selectAll().where { ScheduledTransactions.loanAccountId eq loanAccountId }.toList()) {
        val current = row[ScheduledTransactions.nextDate].toCalendarDate()
        val next = if (row[ScheduledTransactions.dayOfMonth] == day) current
            else Amortization.dayInMonth(current.year, current.monthNumber, day)
        val payment = Amortization.paymentOn(next, terms[LoanTermsTable.monthlyPayment], changes)
        ScheduledTransactions.update({ ScheduledTransactions.id eq row[ScheduledTransactions.id] }) {
            it[dayOfMonth] = day
            it[nextDate] = next.toStoredMillis()
            it[amount] = -(payment + terms[LoanTermsTable.escrowPayment])
        }
    }
}
