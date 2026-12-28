package com.financeapp.ui.reports

import com.financeapp.domain.model.CapitalGainsReport
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.WashSaleReplacement
import com.financeapp.domain.reporting.gainTerm
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** TODO 3.6: how a wash sale's row and the report describe IRA/401k repurchases and left-out sales. */
class WashSaleNoteTest {
    private fun gain(vararg replacements: WashSaleReplacement): RealizedGain {
        val sold = LocalDate(2025, 3, 1)
        val acquired = LocalDate(2024, 1, 2)
        return RealizedGain(
            sale = LotSale(id = 1, accountId = 1, symbol = "VTI", acquiredDate = 0, saleDate = 0, shares = 10.0, costBasis = 1_000_00, proceeds = 800_00),
            accountName = "Brokerage", acquired = acquired, sold = sold, term = gainTerm(acquired, sold),
            shares = 10.0, proceeds = 800_00, costBasis = 1_000_00,
            washSaleDisallowed = replacements.sumOf { it.disallowed }, washReplacements = replacements.toList()
        )
    }

    @Test
    fun `a loss bought back in both kinds of account names each part`() {
        val note = washSaleNote(
            gain(
                WashSaleReplacement(1, LocalDate(2025, 3, 5), 4.0, 80_00),
                WashSaleReplacement(2, LocalDate(2025, 3, 10), 6.0, 120_00, permanent = true)
            )
        )
        assertEquals(
            "Wash sale (W): $200.00 loss disallowed, $80.00 added to the basis of 4.0000 shares bought 2025-03-05; " +
                "$120.00 disallowed for good: bought back in a tax-advantaged account (6.0000 shares bought 2025-03-10)",
            note
        )
    }

    @Test
    fun `a loss bought back only in a taxable account reads as before`() {
        assertEquals(
            "Wash sale (W): $200.00 loss disallowed, added to the basis of 10.0000 shares bought 2025-03-05",
            washSaleNote(gain(WashSaleReplacement(1, LocalDate(2025, 3, 5), 10.0, 200_00)))
        )
    }

    @Test
    fun `shares of another symbol treated as identical are named`() {
        assertEquals(
            "Wash sale (W): $200.00 loss disallowed, added to the basis of 10.0000 ITOT shares bought 2025-03-05",
            washSaleNote(gain(WashSaleReplacement(1, LocalDate(2025, 3, 5), 10.0, 200_00, symbol = "ITOT")))
        )
    }

    @Test
    fun `the left-out note counts tax-advantaged sales`() {
        assertNull(taxAdvantagedSalesNote(CapitalGainsReport()))
        assertEquals(
            "2 sales in tax-advantaged accounts (IRA/401k) aren't listed: they aren't taxable.",
            taxAdvantagedSalesNote(CapitalGainsReport(taxAdvantagedSalesLeftOut = 2))
        )
    }
}
