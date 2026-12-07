package com.financeapp.ui.components

import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Money formatting and parsing edges: the functions every amount on screen goes through. */
class CurrencyFormattingEdgeTest {

    @Test
    fun `zero has no sign even when signs are requested`() {
        assertEquals("$0.00", formatCurrency(0))
        assertEquals("$0.00", formatCurrency(0, showSign = true))
    }

    @Test
    fun `a single cent keeps its sign and padding`() {
        assertEquals("-$0.01", formatCurrency(-1))
        assertEquals("+$0.01", formatCurrency(1, showSign = true))
        assertEquals("$0.01", formatCurrency(1))
    }

    @Test
    fun `whole dollars are grouped in thousands`() {
        assertEquals("$1,234,567.89", formatCurrency(123_456_789))
        assertEquals("-$1,000.00", formatCurrency(-100_000))
        assertEquals("$999.99", formatCurrency(99_999))
    }

    @Test
    fun `the largest storable amount formats exactly`() {
        assertEquals("$92,233,720,368,547,758.07", formatCurrency(Long.MAX_VALUE))
    }

    @Ignore("BUG 0.11: formatCurrency(Long.MIN_VALUE) overflows abs() and prints garbage")
    @Test
    fun `the smallest storable amount formats exactly`() {
        assertEquals("-$92,233,720,368,547,758.08", formatCurrency(Long.MIN_VALUE))
    }

    @Test
    fun `currency codes map to symbols case-insensitively, unknown codes are spelled out`() {
        assertEquals("€", currencySymbol("eur"))
        assertEquals("$", currencySymbol(""))
        assertEquals("CHF ", currencySymbol("CHF"))
        assertEquals("-SEK 1.50", formatCurrency(-150, currencyCode = "SEK"))
        assertEquals("+£12.00", formatCurrency(1_200, currencyCode = "GBP", showSign = true))
    }

    @Test
    fun `cents convert to an editable decimal string without separators`() {
        assertEquals("0.00", formatCentsToDecimal(0))
        assertEquals("-0.05", formatCentsToDecimal(-5))
        assertEquals("1000.00", formatCentsToDecimal(100_000))
    }

    @Test
    fun `a third decimal rounds half up`() {
        assertEquals(101L, parseDecimalToCents("1.005"))
        assertEquals(100L, parseDecimalToCents("1.004"))
        assertEquals(100L, parseDecimalToCents("0.995"))
    }

    @Test
    fun `signs, whitespace and thousands separators parse`() {
        assertEquals(-50L, parseDecimalToCents("-0.5"))
        assertEquals(1_230L, parseDecimalToCents(" 12.3 "))
        assertEquals(123_456L, parseDecimalToCents("1,234.56"))
        assertEquals(0L, parseDecimalToCents("-0"))
        assertEquals(700L, parseDecimalToCents("7"))
    }

    @Test
    fun `malformed amounts are rejected`() {
        assertNull(parseDecimalToCents("1.2.3"))
        assertNull(parseDecimalToCents("abc"))
        assertNull(parseDecimalToCents(""))
        assertNull(parseDecimalToCents("-"))
        assertNull(parseDecimalToCents("+5"))
        assertNull(parseDecimalToCents("1e5"))
    }

    @Ignore("BUG 0.11: every comma is stripped, so a comma decimal separator makes 12,50 into $1,250.00")
    @Test
    fun `a comma used as a decimal separator is not read as a thousands separator`() {
        assertNull(parseDecimalToCents("12,50"))
    }

    @Ignore("BUG 0.11: wholePart * 100 overflows for amounts above ~$92 quadrillion and wraps to a wrong value")
    @Test
    fun `an amount too large to store is rejected instead of wrapping`() {
        assertNull(parseDecimalToCents("92233720368547758.08"))
    }

    @Test
    fun `confirm buttons only accept amounts above zero`() {
        assertNull(parsePositiveCents("0.00"))
        assertNull(parsePositiveCents("-1"))
        assertEquals(1L, parsePositiveCents("0.01"))
    }

    @Test
    fun `share counts must be finite and positive`() {
        assertEquals(1000.5, parsePositiveShares("1,000.5"))
        assertNull(parsePositiveShares("NaN"))
        assertNull(parsePositiveShares("Infinity"))
        assertNull(parsePositiveShares("0"))
    }

    @Test
    fun `percentages round half up to the requested decimals`() {
        assertEquals("+13%", formatPercent(12.5, decimals = 0))
        assertEquals("0.0%", formatPercent(0.0))
        assertEquals("-3.25%", formatPercent(-3.25, decimals = 2, showSign = false))
    }

    @Ignore("BUG NEW: a tiny negative percentage that rounds to zero is shown as \"-0.0%\"")
    @Test
    fun `a percentage that rounds to zero has no minus sign`() {
        assertEquals("0.0%", formatPercent(-0.04))
    }

    @Test
    fun `isValidAmount accepts at most two decimals and negatives only when allowed`() {
        assertTrue(isValidAmount("12.3"))
        assertTrue(isValidAmount("0"))
        assertFalse(isValidAmount("12.345"))
        assertFalse(isValidAmount("-5"))
        assertTrue(isValidAmount("-5", allowNegative = true))
        assertFalse(isValidAmount(""))
        assertFalse(isValidAmount("1,000"))
    }

    @Test
    fun `formatAmountWithCommas groups the whole part only`() {
        assertEquals("1,234,567.5", formatAmountWithCommas("1234567.5"))
        assertEquals("-1,234", formatAmountWithCommas("-1234"))
        assertEquals("-123", formatAmountWithCommas("-123"))
        assertEquals("999", formatAmountWithCommas("999"))
        assertEquals("abc", formatAmountWithCommas("abc"))
    }
}
