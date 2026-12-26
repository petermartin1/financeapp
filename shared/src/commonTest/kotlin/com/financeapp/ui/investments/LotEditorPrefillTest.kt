package com.financeapp.ui.investments

import com.financeapp.domain.model.HoldingLot
import com.financeapp.ui.components.parsePositiveCents
import com.financeapp.ui.components.parsePositiveShares
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class LotEditorPrefillTest {
    private inline fun withLocale(locale: Locale, block: () -> Unit) {
        val original = Locale.getDefault()
        try { Locale.setDefault(locale); block() } finally { Locale.setDefault(original) }
    }

    @Test
    fun `editing a lot round-trips its shares and cost under a comma-decimal locale`() = withLocale(Locale.GERMANY) {
        val lot = HoldingLot(holdingId = 1, acquiredDate = 0, purpose = null, shares = 1.5, costBasis = 12_345)

        val (shares, cost) = lotEditorPrefill(lot)

        // Saving the dialog unchanged must not turn 1.5 shares into 15,000 or $123.45 into $12,345.
        assertEquals(1.5, parsePositiveShares(shares))
        assertEquals(12_345L, parsePositiveCents(cost))
    }

    @Test
    fun `editing a lot keeps every decimal of its shares`() {
        for (shares in listOf(1.23456789, 0.00001234, 10.0, 1234567.891, 1.0 / 3.0)) {
            val lot = HoldingLot(holdingId = 1, acquiredDate = 0, purpose = null, shares = shares, costBasis = 0)
            assertEquals(shares, parsePositiveShares(lotEditorPrefill(lot).first))
        }
    }

    @Test
    fun `share counts show the decimals they have, so typing the number shown sells everything`() {
        assertEquals("10.12344", formatHoldingShares(10.12344))
        assertEquals("10.12346", formatHoldingShares(10.12346))
        assertEquals("0.00001234", formatHoldingShares(0.00001234))
        assertEquals("1,234.5000", formatHoldingShares(1234.5))
        assertEquals("0.3000", formatHoldingShares(0.1 + 0.2))
    }

    @Test
    fun `shares with an unknown purchase date can be sold on any date`() {
        val lot = HoldingLot(id = 1, holdingId = 1, acquiredDate = kotlinx.datetime.LocalDate(2026, 12, 1).toEpochMillis(), purpose = null, shares = 10.0, costBasis = 0)
        val lastYear = kotlinx.datetime.LocalDate(2025, 1, 1)

        assertEquals(0.0, saleSharesAvailable(listOf(lot), lastYear, null))
        assertEquals(10.0, saleSharesAvailable(listOf(lot.copy(dateUnknown = true)), lastYear, null))
    }
}
