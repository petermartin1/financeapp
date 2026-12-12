package com.financeapp.domain.repository

import com.financeapp.domain.model.LoanTerms
import kotlinx.datetime.LocalDate

/** Loan/mortgage repayment terms and payments (TODO 2.3). */
interface LoanRepository {
    suspend fun getTerms(accountId: Long): LoanTerms?

    /** Creates or replaces the loan account's terms. */
    suspend fun saveTerms(terms: LoanTerms)

    /**
     * Records one loan payment atomically: the whole [paymentCents] as a linked transfer from
     * [fromAccountId] into the loan, and [interestCents] charged to the loan under the EXPENSE
     * category "Loan Interest". The loan's balance therefore drops by the principal only, the paying
     * account shows one line, and the interest shows up as an expense in reports.
     */
    suspend fun recordPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        paymentCents: Long,
        interestCents: Long
    )
}
