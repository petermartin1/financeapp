package com.financeapp.domain.model

/**
 * The repayment terms of a [AccountType.LOAN] account (TODO 2.3). The amount owed is not stored
 * here: it is the account's balance (negated), so payments recorded in the register drive it.
 *
 * @param annualRateMilliPercent the annual interest rate in thousandths of a percent (6.125% = 6125)
 * @param monthlyPaymentCents the regular principal + interest payment
 * @param paymentDayOfMonth 1..31; a day past a month's end falls on its last day
 */
data class LoanTerms(
    val accountId: Long,
    val annualRateMilliPercent: Int,
    val monthlyPaymentCents: Long,
    val paymentDayOfMonth: Int
)
