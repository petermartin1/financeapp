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

    @Test
    fun `a comma is only ever a thousands separator`() {
        for (text in listOf("1,5", "12,50", "1,23,456", "1234,567", "1.5,0", ",5")) {
            assertNull(parsePositiveShares(text), text)
            assertNull(com.financeapp.ui.goals.GoalsViewModel.parseDollarsToCents(text), text)
            assertNull(com.financeapp.ui.settings.parseThresholdCents(text), text)
        }
        assertEquals(1234567.25, parsePositiveShares(" 1,234,567.25 "))
        assertEquals(1_234_567_25L, com.financeapp.ui.goals.GoalsViewModel.parseDollarsToCents("$1,234,567.25"))
        assertEquals(1_234_50L, com.financeapp.ui.settings.parseThresholdCents("$1,234.5"))
    }
}
