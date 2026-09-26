package com.financeapp.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Dialog amount entry must never turn unparseable or zero input into a $0 posting: every
 * confirm button is gated on [parsePositiveCents] / [parsePositiveShares] returning non-null.
 */
class AmountInputParsingTest {

    @Test
    fun `parseDecimalToCents accepts a leading decimal point`() {
        // The add-transaction field's filter allows ".50"; it must not parse to null (then $0).
        assertEquals(50L, parseDecimalToCents(".50"))
        assertEquals(5L, parseDecimalToCents(".05"))
        assertEquals(-50L, parseDecimalToCents("-.5"))
    }

    @Test
    fun `parseDecimalToCents rejects non-digit fraction parts`() {
        assertNull(parseDecimalToCents("1.-5"))
        assertNull(parseDecimalToCents("1.+5"))
        assertNull(parseDecimalToCents("."))
        assertNull(parseDecimalToCents("-"))
    }

    @Test
    fun `parsePositiveCents returns cents only for a valid amount greater than zero`() {
        assertEquals(1_234_56L, parsePositiveCents("1,234.56"))
        assertEquals(50L, parsePositiveCents(".50"))
        assertNull(parsePositiveCents(""))
        assertNull(parsePositiveCents("abc"))
        assertNull(parsePositiveCents("0"))
        assertNull(parsePositiveCents("0.00"))
        assertNull(parsePositiveCents("-5"))
    }

    @Test
    fun `parsePositiveShares returns a finite share count greater than zero`() {
        assertEquals(1.5, parsePositiveShares("1.5"))
        assertEquals(0.001, parsePositiveShares(".001"))
        assertEquals(1234.0, parsePositiveShares("1,234"))
        assertNull(parsePositiveShares(""))
        assertNull(parsePositiveShares("abc"))
        assertNull(parsePositiveShares("0"))
        assertNull(parsePositiveShares("-2"))
        assertNull(parsePositiveShares("NaN"))
        assertNull(parsePositiveShares("Infinity"))
    }
}
