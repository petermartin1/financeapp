package com.financeapp.domain.loans

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 2.3: loan/mortgage amortization, principal/interest split and payoff projection. */
class AmortizationTest {
    private val sixPercent = 6_000 // milli-percent: 6.000%

    @Test
    fun `monthly interest is the balance times the annual rate over twelve, rounded half-up to the cent`() {
        assertEquals(100_000L, Amortization.monthlyInterest(20_000_000L, sixPercent)) // $200k at 6% = $1,000.00
        // $1,234.56 at 6.125%: 123456 * 6125 / 1_200_000 = 630.14 cents -> 630
        assertEquals(630L, Amortization.monthlyInterest(123_456L, 6_125))
        // 0.5 cent rounds up: 100 cents at 6% = 0.5 cents
        assertEquals(1L, Amortization.monthlyInterest(100L, sixPercent))
        assertEquals(0L, Amortization.monthlyInterest(20_000_000L, 0))
        assertEquals(0L, Amortization.monthlyInterest(0L, sixPercent))
    }

    @Test
    fun `the calculated level payment is the annuity formula rounded up so the loan pays off within the term`() {
        // Exact: $1,199.1011; rounding to the nearest cent ($1,199.10) would leave a 361st payment of $1.05.
        assertEquals(119_911L, Amortization.paymentFor(20_000_000L, sixPercent, 360))
        assertEquals(360, Amortization.project(20_000_000L, sixPercent, 119_911L, LocalDate(2027, 1, 1))!!.paymentCount)
        assertEquals(10_000L, Amortization.paymentFor(120_000L, 0, 12)) // no interest: principal / months
        assertEquals(10_001L, Amortization.paymentFor(120_001L, 0, 12)) // rounded up so it pays off on time
        assertEquals(0L, Amortization.paymentFor(0L, sixPercent, 12))
    }

    @Test
    fun `each payment splits into interest on the remaining balance and principal`() {
        val p = Amortization.project(20_000_000L, sixPercent, 119_910L, LocalDate(2027, 1, 1))!!
        val first = p.rows.first()
        assertEquals(LocalDate(2027, 1, 1), first.date)
        assertEquals(100_000L, first.interestCents)
        assertEquals(19_910L, first.principalCents)
        assertEquals(119_910L, first.paymentCents)
        assertEquals(20_000_000L - 19_910L, first.remainingCents)
        val second = p.rows[1]
        assertEquals(LocalDate(2027, 2, 1), second.date)
        assertEquals(Amortization.monthlyInterest(first.remainingCents, sixPercent), second.interestCents)
    }

    @Test
    fun `the projection pays off exactly, with a smaller final payment`() {
        val p = Amortization.project(20_000_000L, sixPercent, 119_911L, LocalDate(2027, 1, 1))!!
        assertEquals(360, p.paymentCount)
        assertEquals(LocalDate(2056, 12, 1), p.payoffDate)
        assertEquals(0L, p.rows.last().remainingCents)
        assertEquals(20_000_000L, p.rows.sumOf { it.principalCents }, "principal repaid equals the balance")
        assertEquals(p.rows.sumOf { it.interestCents }, p.totalInterestCents)
        assertTrue(p.rows.last().paymentCents <= 119_911L)
        assertTrue(p.rows.dropLast(1).all { it.paymentCents == 119_911L })
    }

    @Test
    fun `a lender-quoted payment rounded down leaves a small extra final payment, shown honestly`() {
        val p = Amortization.project(20_000_000L, sixPercent, 119_910L, LocalDate(2027, 1, 1))!!
        assertEquals(361, p.paymentCount)
        assertEquals(105L, p.rows.last().paymentCents)
        assertEquals(20_000_000L, p.rows.sumOf { it.principalCents })
    }

    @Test
    fun `extra principal pays the loan off sooner and saves interest`() {
        val base = Amortization.project(20_000_000L, sixPercent, 119_910L, LocalDate(2027, 1, 1))!!
        val extra = Amortization.project(20_000_000L, sixPercent, 119_910L, LocalDate(2027, 1, 1), extraPrincipalCents = 20_000L)!!
        assertTrue(extra.paymentCount < base.paymentCount)
        assertTrue(extra.totalInterestCents < base.totalInterestCents)
        assertEquals(20_000_000L, extra.rows.sumOf { it.principalCents })
    }

    @Test
    fun `a payment that does not cover the interest never pays off`() {
        assertNull(Amortization.project(20_000_000L, sixPercent, 100_000L, LocalDate(2027, 1, 1)))
        assertNull(Amortization.project(20_000_000L, sixPercent, 50_000L, LocalDate(2027, 1, 1)))
    }

    @Test
    fun `a paid-off loan projects no payments`() {
        val p = Amortization.project(0L, sixPercent, 119_910L, LocalDate(2027, 1, 1))!!
        assertEquals(0, p.paymentCount)
        assertEquals(0L, p.totalInterestCents)
        assertNull(p.payoffDate)
    }

    @Test
    fun `payment dates on the 31st clamp to short month ends without drifting`() {
        val p = Amortization.project(300_000L, 0, 100_000L, LocalDate(2027, 1, 31))!!
        assertEquals(listOf(LocalDate(2027, 1, 31), LocalDate(2027, 2, 28), LocalDate(2027, 3, 31)), p.rows.map { it.date })
    }

    @Test
    fun `the next payment date is this month's payment day unless it has passed`() {
        assertEquals(LocalDate(2026, 12, 15), Amortization.nextPaymentDate(LocalDate(2026, 12, 12), 15))
        assertEquals(LocalDate(2026, 12, 12), Amortization.nextPaymentDate(LocalDate(2026, 12, 12), 12))
        assertEquals(LocalDate(2027, 1, 1), Amortization.nextPaymentDate(LocalDate(2026, 12, 12), 1))
        assertEquals(LocalDate(2027, 2, 28), Amortization.nextPaymentDate(LocalDate(2027, 2, 1), 31))
    }

    @Test
    fun `interest rates parse to milli-percent with up to three decimals`() {
        assertEquals(6_000, parseRateMilliPercent("6"))
        assertEquals(6_125, parseRateMilliPercent("6.125"))
        assertEquals(6_500, parseRateMilliPercent(" 6.5% "))
        assertEquals(0, parseRateMilliPercent("0"))
        assertNull(parseRateMilliPercent("6.1255"))
        assertNull(parseRateMilliPercent("-1"))
        assertNull(parseRateMilliPercent("101"))
        assertNull(parseRateMilliPercent("abc"))
        assertNull(parseRateMilliPercent(""))
        assertEquals("6.125%", formatRateMilliPercent(6_125))
        assertEquals("6%", formatRateMilliPercent(6_000))
        assertEquals("6.5%", formatRateMilliPercent(6_500))
    }
}
