package com.financeapp.domain.model

import com.financeapp.domain.loans.PaymentSplit
import com.financeapp.domain.loans.RateChange
import kotlinx.datetime.LocalDate

/**
 * The repayment terms of a [AccountType.LOAN] account (TODO 2.3). The amount owed is not stored
 * here: it is the account's balance (negated), so payments recorded in the register drive it.
 *
 * @param annualRateMilliPercent the annual interest rate in thousandths of a percent (6.125% = 6125)
 * @param monthlyPaymentCents the regular principal + interest payment
 * @param paymentDayOfMonth 1..31; a day past a month's end falls on its last day
 * @param escrowCents the tax/insurance escrow paid on top of [monthlyPaymentCents] each month
 *   (TODO 2.9). It is charged to the "Loan Escrow" expense category and never reduces the loan.
 */
data class LoanTerms(
    val accountId: Long,
    val annualRateMilliPercent: Int,
    val monthlyPaymentCents: Long,
    val paymentDayOfMonth: Int,
    val escrowCents: Long = 0
) {
    /** What leaves the paying account each month: principal + interest + escrow. */
    val totalMonthlyPaymentCents: Long get() = monthlyPaymentCents + escrowCents
}

/**
 * An adjustable-rate change of a loan (TODO 2.9): from [effectiveDate] on, payments use
 * [annualRateMilliPercent] and, when set, [monthlyPaymentCents] as the principal + interest payment.
 */
data class LoanRateChange(
    val id: Long = 0,
    val accountId: Long,
    val effectiveDate: LocalDate,
    val annualRateMilliPercent: Int,
    val monthlyPaymentCents: Long? = null
) {
    fun toRateChange() = RateChange(effectiveDate, annualRateMilliPercent, monthlyPaymentCents)
}

/** The schedule that pays a loan each month (TODO 2.9), as shown in the loan's details. */
data class ScheduledLoanPayment(
    val scheduledId: Long,
    val fromAccountId: Long,
    val fromAccountName: String,
    val nextDate: LocalDate
)

/** What one entered scheduled loan payment recorded: its interest/principal split and escrow. */
data class RecordedLoanPayment(val split: PaymentSplit, val escrowCents: Long) {
    val totalCents: Long get() = split.totalCents + escrowCents
}
