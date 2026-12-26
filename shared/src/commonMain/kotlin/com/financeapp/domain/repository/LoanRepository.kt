package com.financeapp.domain.repository

import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.model.RecordedLoanPayment
import com.financeapp.domain.model.ScheduledLoanPayment
import kotlinx.datetime.LocalDate

/** Loan/mortgage repayment terms and payments (TODO 2.3, 2.9). */
interface LoanRepository {
    suspend fun getTerms(accountId: Long): LoanTerms?

    /**
     * Creates or replaces the loan account's terms. A schedule paying this loan follows them: its
     * amount is the total payment (principal + interest + escrow) in effect on its next date, and a
     * new payment day moves that date within its month. Rate changes update it the same way.
     */
    suspend fun saveTerms(terms: LoanTerms)

    /**
     * Records one loan payment atomically: [paymentCents] + [escrowCents] as a linked transfer from
     * [fromAccountId] into the loan, [interestCents] charged to the loan under the EXPENSE category
     * "Loan Interest" and [escrowCents] under "Loan Escrow". The loan's balance therefore drops by
     * the principal only, the paying account shows one line, and interest and escrow show up as
     * expenses in reports. [importId], when given, is stored on the paying account's line.
     */
    suspend fun recordPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        paymentCents: Long,
        interestCents: Long,
        escrowCents: Long = 0,
        importId: String? = null
    )

    /** The loan's adjustable-rate changes, oldest first (TODO 2.9). */
    suspend fun getRateChanges(accountId: Long): List<LoanRateChange>

    /** Adds a rate change; at most one per loan per date. Returns its id. */
    suspend fun addRateChange(change: LoanRateChange): Long

    suspend fun deleteRateChange(id: Long)

    /**
     * Schedules the monthly payment of [loanAccountId] from [fromAccountId], first on [firstDate]
     * (TODO 2.9). Requires terms; a loan has at most one such schedule. Returns the schedule id.
     */
    suspend fun schedulePayment(loanAccountId: Long, fromAccountId: Long, firstDate: LocalDate): Long

    /** The schedule paying this loan, or null. */
    suspend fun getScheduledPayment(loanAccountId: Long): ScheduledLoanPayment?

    /** Deletes the schedule paying this loan, if any. Payments already entered stay. */
    suspend fun cancelScheduledPayment(loanAccountId: Long)

    /**
     * Enters one occurrence of a scheduled loan payment dated [date], split by the amortization:
     * interest on what is owed as of [date] at the rate in effect then, the rest of the payment in
     * effect then to principal (never more than is owed), plus the escrow. Returns null and records
     * nothing when the loan has no terms or nothing is owed as of [date] (see [isPaidOff]).
     */
    suspend fun recordScheduledPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        importId: String
    ): RecordedLoanPayment?

    /**
     * Makes [transactionId], a payment the bank import already brought into the paying account, the
     * paying side of a loan payment, split as in [recordScheduledPayment]. It keeps its date, amount,
     * payee and memo; like every transfer it has no category. Returns null and changes nothing when
     * the user already made it a transfer or split it, or nothing is owed.
     */
    suspend fun recordImportedPayment(loanAccountId: Long, transactionId: Long): RecordedLoanPayment?

    /** True once the loan has entries and nothing is owed; false for one that hasn't started. */
    suspend fun isPaidOff(loanAccountId: Long): Boolean
}
