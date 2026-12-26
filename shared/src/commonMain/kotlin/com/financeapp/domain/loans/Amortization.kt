package com.financeapp.domain.loans

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** One scheduled loan payment and how it splits between interest and principal (all cents). */
data class AmortizationRow(
    val number: Int,
    val date: LocalDate,
    val paymentCents: Long,
    val interestCents: Long,
    val principalCents: Long,
    val remainingCents: Long
)

/**
 * An adjustable-rate (ARM) change (TODO 2.9): from [effectiveDate] on, payments use
 * [annualRateMilliPercent] and, when set, [monthlyPaymentCents] as the new principal + interest
 * payment. A change without a payment keeps the payment in effect before it.
 */
data class RateChange(
    val effectiveDate: LocalDate,
    val annualRateMilliPercent: Int,
    val monthlyPaymentCents: Long? = null
)

/** How one payment divides between interest and principal (cents). */
data class PaymentSplit(val interestCents: Long, val principalCents: Long) {
    val totalCents: Long get() = interestCents + principalCents
}

/** The payments left until a loan is paid off. [payoffDate] is null when nothing is owed. */
data class PayoffProjection(val rows: List<AmortizationRow>) {
    val paymentCount: Int get() = rows.size
    val payoffDate: LocalDate? get() = rows.lastOrNull()?.date
    val totalInterestCents: Long get() = rows.sumOf { it.interestCents }
}

/**
 * Monthly-compounding fixed-rate amortization (TODO 2.3). Rates are in milli-percent (6.125% =
 * 6125), so the monthly rate is rate / 1,200,000. Interest is computed in integer cents, rounded
 * half-up each month, as lenders do.
 */
object Amortization {
    private const val MONTHLY_RATE_DENOMINATOR = 1_200_000L
    /** Safety stop: 100 years of monthly payments. */
    const val MAX_PAYMENTS = 1_200

    fun monthlyInterest(owedCents: Long, annualRateMilliPercent: Int): Long {
        if (owedCents <= 0 || annualRateMilliPercent <= 0) return 0
        return (owedCents * annualRateMilliPercent + MONTHLY_RATE_DENOMINATOR / 2) / MONTHLY_RATE_DENOMINATOR
    }

    /**
     * The level monthly payment that repays [principalCents] over [months], by the annuity formula in
     * decimal arithmetic, rounded UP to the cent so the loan is repaid within [months] (rounding to
     * the nearest cent can leave a tiny extra payment).
     */
    fun paymentFor(principalCents: Long, annualRateMilliPercent: Int, months: Int): Long {
        require(months > 0) { "The term must be at least one month" }
        if (principalCents <= 0) return 0
        if (annualRateMilliPercent <= 0) return (principalCents + months - 1) / months
        val mc = MathContext.DECIMAL128
        val r = BigDecimal(annualRateMilliPercent).divide(BigDecimal(MONTHLY_RATE_DENOMINATOR), mc)
        val growth = (BigDecimal.ONE + r).pow(months, mc)
        val exact = BigDecimal(principalCents).multiply(r, mc).multiply(growth, mc).divide(growth - BigDecimal.ONE, mc)
        // A whole number of cents but for the last digits' rounding isn't bumped up a cent.
        return exact.setScale(6, RoundingMode.HALF_UP).setScale(0, RoundingMode.CEILING).toLong()
    }

    /**
     * Projects the payments from [firstPaymentDate] (then on [paymentDayOfMonth] each month, clamped
     * to short months) until [owedCents] is repaid, adding [extraPrincipalCents] to each payment. The last
     * payment is only what is still owed. Returns null when the payment doesn't cover the interest
     * (the loan would never be paid off).
     */
    fun project(
        owedCents: Long,
        annualRateMilliPercent: Int,
        paymentCents: Long,
        firstPaymentDate: LocalDate,
        extraPrincipalCents: Long = 0,
        rateChanges: List<RateChange> = emptyList(),
        paymentDayOfMonth: Int = firstPaymentDate.dayOfMonth
    ): PayoffProjection? {
        val rows = mutableListOf<AmortizationRow>()
        var owed = owedCents
        val extra = extraPrincipalCents.coerceAtLeast(0)
        val changes = rateChanges.sortedBy { it.effectiveDate }
        while (owed > 0) {
            if (rows.size >= MAX_PAYMENTS) return null
            val date = firstPaymentDate.plus(rows.size, DateTimeUnit.MONTH)
                .let { if (rows.isEmpty()) it else dayInMonth(it.year, it.monthNumber, paymentDayOfMonth) }
            val perMonth = paymentOn(date, paymentCents, changes) + extra
            val interest = monthlyInterest(owed, rateOn(date, annualRateMilliPercent, changes))
            if (perMonth <= interest) return null
            val principal = minOf(perMonth - interest, owed)
            owed -= principal
            rows += AmortizationRow(
                number = rows.size + 1,
                date = date,
                paymentCents = interest + principal,
                interestCents = interest,
                principalCents = principal,
                remainingCents = owed
            )
        }
        return PayoffProjection(rows)
    }

    /**
     * The annual rate for a payment dated [date]: that of the latest [changes] entry effective on or
     * before it, else [baseRateMilliPercent] (the rate in the loan's terms).
     */
    fun rateOn(date: LocalDate, baseRateMilliPercent: Int, changes: List<RateChange>): Int =
        changes.filter { it.effectiveDate <= date }.maxByOrNull { it.effectiveDate }?.annualRateMilliPercent
            ?: baseRateMilliPercent

    /**
     * The principal + interest payment for a payment dated [date]: that of the latest [changes] entry
     * on or before it that sets a payment, else [basePaymentCents].
     */
    fun paymentOn(date: LocalDate, basePaymentCents: Long, changes: List<RateChange>): Long =
        changes.filter { it.effectiveDate <= date && it.monthlyPaymentCents != null }
            .maxByOrNull { it.effectiveDate }?.monthlyPaymentCents
            ?: basePaymentCents

    /**
     * Splits one payment of [paymentCents] against [owedCents]: first the month's interest, then
     * principal, but never more principal than is owed (the final payment is smaller). A payment
     * below the interest is all interest. Nothing owed splits to zero.
     */
    fun splitPayment(owedCents: Long, annualRateMilliPercent: Int, paymentCents: Long): PaymentSplit {
        if (owedCents <= 0 || paymentCents <= 0) return PaymentSplit(0, 0)
        val interest = minOf(monthlyInterest(owedCents, annualRateMilliPercent), paymentCents)
        return PaymentSplit(interest, minOf(paymentCents - interest, owedCents))
    }

    /** The first payment date on or after [today] falling on [paymentDayOfMonth] (clamped to month end). */
    fun nextPaymentDate(today: LocalDate, paymentDayOfMonth: Int): LocalDate {
        val thisMonth = dayInMonth(today.year, today.monthNumber, paymentDayOfMonth)
        if (thisMonth >= today) return thisMonth
        val next = LocalDate(today.year, today.monthNumber, 1).plus(1, DateTimeUnit.MONTH)
        return dayInMonth(next.year, next.monthNumber, paymentDayOfMonth)
    }

    /** [day] of the month, or the month's last day when it is shorter. */
    internal fun dayInMonth(year: Int, month: Int, day: Int): LocalDate {
        val lastDay = LocalDate(year, month, 1).plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY).dayOfMonth
        return LocalDate(year, month, day.coerceIn(1, lastDay))
    }
}

private val RATE_PATTERN = Regex("""^(\d{1,3})(?:\.(\d{1,3}))?$""")

/** Parses an annual rate such as "6.125" or "6.5%" into milli-percent; null if invalid or over 100%. */
fun parseRateMilliPercent(text: String): Int? {
    val match = RATE_PATTERN.matchEntire(text.trim().removeSuffix("%").trim()) ?: return null
    val whole = match.groupValues[1].toInt()
    val frac = match.groupValues[2].padEnd(3, '0').toInt()
    val value = whole * 1_000 + frac
    return value.takeIf { it <= 100_000 }
}

/** "6.125%", "6.5%", "6%". */
fun formatRateMilliPercent(milliPercent: Int): String {
    val whole = milliPercent / 1_000
    val frac = (milliPercent % 1_000).toString().padStart(3, '0').trimEnd('0')
    return if (frac.isEmpty()) "$whole%" else "$whole.$frac%"
}
