package com.financeapp.domain.loans

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.math.pow
import kotlin.math.ceil

/** One scheduled loan payment and how it splits between interest and principal (all cents). */
data class AmortizationRow(
    val number: Int,
    val date: LocalDate,
    val paymentCents: Long,
    val interestCents: Long,
    val principalCents: Long,
    val remainingCents: Long
)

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
     * The level monthly payment that repays [principalCents] over [months]. The annuity formula
     * needs a power, so it is evaluated in floating point, then rounded UP to the cent so the loan
     * is repaid within [months] (rounding to the nearest cent can leave a tiny extra payment). The
     * stored and projected amounts stay integer cents.
     */
    fun paymentFor(principalCents: Long, annualRateMilliPercent: Int, months: Int): Long {
        require(months > 0) { "The term must be at least one month" }
        if (principalCents <= 0) return 0
        if (annualRateMilliPercent <= 0) return (principalCents + months - 1) / months
        val r = annualRateMilliPercent.toDouble() / MONTHLY_RATE_DENOMINATOR
        // Tolerance so a result that is a whole number of cents up to float noise isn't bumped up a cent.
        return ceil(principalCents * r / (1 - (1 + r).pow(-months)) - 1e-6).toLong()
    }

    /**
     * Projects the payments from [firstPaymentDate] (then the same day each month, clamped to short
     * months) until [owedCents] is repaid, adding [extraPrincipalCents] to each payment. The last
     * payment is only what is still owed. Returns null when the payment doesn't cover the interest
     * (the loan would never be paid off).
     */
    fun project(
        owedCents: Long,
        annualRateMilliPercent: Int,
        paymentCents: Long,
        firstPaymentDate: LocalDate,
        extraPrincipalCents: Long = 0
    ): PayoffProjection? {
        val rows = mutableListOf<AmortizationRow>()
        var owed = owedCents
        val perMonth = paymentCents + extraPrincipalCents.coerceAtLeast(0)
        while (owed > 0) {
            if (rows.size >= MAX_PAYMENTS) return null
            val interest = monthlyInterest(owed, annualRateMilliPercent)
            if (perMonth <= interest) return null
            val principal = minOf(perMonth - interest, owed)
            owed -= principal
            rows += AmortizationRow(
                number = rows.size + 1,
                date = firstPaymentDate.plus(rows.size, DateTimeUnit.MONTH),
                paymentCents = interest + principal,
                interestCents = interest,
                principalCents = principal,
                remainingCents = owed
            )
        }
        return PayoffProjection(rows)
    }

    /** The first payment date on or after [today] falling on [paymentDayOfMonth] (clamped to month end). */
    fun nextPaymentDate(today: LocalDate, paymentDayOfMonth: Int): LocalDate {
        val thisMonth = dayInMonth(today.year, today.monthNumber, paymentDayOfMonth)
        if (thisMonth >= today) return thisMonth
        val next = LocalDate(today.year, today.monthNumber, 1).plus(1, DateTimeUnit.MONTH)
        return dayInMonth(next.year, next.monthNumber, paymentDayOfMonth)
    }

    private fun dayInMonth(year: Int, month: Int, day: Int): LocalDate {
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
