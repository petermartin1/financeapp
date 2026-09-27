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
}
