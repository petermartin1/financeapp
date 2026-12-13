package com.financeapp.domain.reporting

import com.financeapp.domain.model.Form8949Box
import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TODO 3.6: wash sales in the capital-gains report. A loss is disallowed when the same symbol is
 * bought within 30 days before or after the sale (in any account); the disallowed loss goes into
 * the replacement shares' basis and their holding period includes the sold shares'.
 */
class WashSaleTest {
    private val allTime = ReportDateRange(LocalDate(1970, 1, 1), LocalDate(2100, 1, 1))
    private var nextSaleId = 1L

    private fun sale(
        lotId: Long,
        acquired: LocalDate,
        sold: LocalDate,
        shares: Double,
        cost: Long,
        proceeds: Long,
        symbol: String = "VTI",
        accountId: Long = 1,
        covered: Boolean = false
    ) = LotSale(
        id = nextSaleId++, accountId = accountId, symbol = symbol,
        acquiredDate = acquired.toStoredMillis(), saleDate = sold.toStoredMillis(),
        shares = shares, costBasis = cost, proceeds = proceeds, lotId = lotId, covered = covered
    )

    private fun held(lotId: Long, acquired: LocalDate, shares: Double, symbol: String = "VTI", accountId: Long = 1) =
        HeldLot(lotId = lotId, accountId = accountId, symbol = symbol, acquiredDate = acquired.toStoredMillis(), shares = shares)

    private fun gains(sales: List<LotSale>, held: List<HeldLot> = emptyList(), range: ReportDateRange = allTime): List<RealizedGain> =
        buildCapitalGainsReport(range, sales, mapOf(1L to "Brokerage", 2L to "IRA-free taxable"), held)
            .years.sortedBy { it.year }.flatMap { it.sales }

    @Test
    fun `a loss is disallowed when the same symbol is bought back within 30 days`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val g = gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0))).single()
        assertEquals(800_00L, g.proceeds)
        assertEquals(1_000_00L, g.costBasis)
        assertEquals(200_00L, g.washSaleDisallowed)
        assertEquals("W", g.code)
        assertEquals(0L, g.gainLoss) // -200 + 200 disallowed
        assertEquals(GainTerm.SHORT, g.term)
        assertEquals(LocalDate(2025, 3, 10), g.washReplacements.single().acquired)
        assertEquals(10.0, g.washReplacements.single().shares)
        assertEquals(200_00L, g.washReplacements.single().disallowed)
    }

    @Test
    fun `a purchase within 30 days before the sale is a replacement too, in any account`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        // Bought in another account 30 days before the sale.
        val g = gains(listOf(loss), listOf(held(2, LocalDate(2025, 1, 30), 10.0, accountId = 2))).single()
        assertEquals(200_00L, g.washSaleDisallowed)
    }

    @Test
    fun `the window is 30 days each side and no more`() {
        val sold = LocalDate(2025, 3, 1)
        fun disallowedWith(bought: LocalDate): Long {
            val loss = sale(1, LocalDate(2024, 1, 2), sold, 10.0, cost = 1_000_00, proceeds = 800_00)
            return gains(listOf(loss), listOf(held(2, bought, 10.0))).single().washSaleDisallowed
        }
        assertEquals(200_00L, disallowedWith(LocalDate(2025, 3, 31)))  // 30 days after
        assertEquals(0L, disallowedWith(LocalDate(2025, 4, 1)))         // 31 days after
        assertEquals(200_00L, disallowedWith(LocalDate(2025, 1, 30)))  // 30 days before
        assertEquals(0L, disallowedWith(LocalDate(2025, 1, 29)))        // 31 days before
    }

    @Test
    fun `only the same symbol counts, whatever its case`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        assertEquals(0L, gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 5), 10.0, symbol = "VOO"))).single().washSaleDisallowed)
        assertEquals(200_00L, gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 5), 10.0, symbol = "vti "))).single().washSaleDisallowed)
    }

    @Test
    fun `gains are never wash sales`() {
        val gain = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 800_00, proceeds = 1_000_00)
        val g = gains(listOf(gain), listOf(held(2, LocalDate(2025, 3, 10), 10.0))).single()
        assertEquals(0L, g.washSaleDisallowed)
        assertEquals("", g.code)
        assertEquals(200_00L, g.gainLoss)
    }

    @Test
    fun `the unsold rest of the same lot is not a replacement`() {
        // Bought 10 on Jan 2, sold 5 of them at a loss on Jan 20: the other 5 are the same purchase.
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 1, 20), 5.0, cost = 500_00, proceeds = 400_00)
        assertEquals(0L, gains(listOf(loss), listOf(held(1, LocalDate(2025, 1, 2), 5.0))).single().washSaleDisallowed)
    }

    @Test
    fun `fewer replacement shares disallow only their share of the loss`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val g = gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 4.0))).single()
        assertEquals(80_00L, g.washSaleDisallowed)
        assertEquals(-120_00L, g.gainLoss)
    }

    @Test
    fun `a partial disallowance is rounded to the cent and the parts add up`() {
        // A $100.01 loss on 3 shares; 1 then 1 replaced by two purchases, 1 not replaced.
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 3.0, cost = 400_01, proceeds = 300_00)
        val g = gains(
            listOf(loss),
            listOf(held(2, LocalDate(2025, 3, 5), 1.0), held(3, LocalDate(2025, 3, 6), 1.0))
        ).single()
        assertEquals(66_67L, g.washSaleDisallowed) // round(10001 * 2 / 3)
        assertEquals(listOf(33_34L, 33_33L), g.washReplacements.map { it.disallowed })
        assertEquals(-33_34L, g.gainLoss)
    }

    @Test
    fun `replacement shares are matched in the order they were bought`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val g = gains(
            listOf(loss),
            listOf(held(3, LocalDate(2025, 3, 20), 10.0), held(2, LocalDate(2025, 2, 20), 6.0))
        ).single()
        assertEquals(listOf(LocalDate(2025, 2, 20), LocalDate(2025, 3, 20)), g.washReplacements.map { it.acquired })
        assertEquals(listOf(6.0, 4.0), g.washReplacements.map { it.shares })
        assertEquals(listOf(120_00L, 80_00L), g.washReplacements.map { it.disallowed })
    }

    @Test
    fun `the disallowed loss raises the replacement's basis and carries its holding period`() {
        // Held Jan 2 2024 to Mar 1 2025 (424 days), sold at a $200 loss; bought back Mar 10 2025.
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val replacementSale = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 6, 1), 10.0, cost = 700_00, proceeds = 900_00)
        val (first, second) = gains(listOf(loss, replacementSale))
        assertEquals(200_00L, first.washSaleDisallowed)
        assertEquals(GainTerm.LONG, first.term)

        assertEquals(900_00L, second.costBasis)          // 700 + 200 disallowed
        assertEquals(200_00L, second.basisAdjustment)
        assertEquals(0L, second.gainLoss)                 // 900 - 900
        assertEquals(LocalDate(2025, 3, 10), second.purchased)
        assertEquals(LocalDate(2024, 1, 11), second.acquired) // Mar 10 2025 less 424 days
        assertEquals(GainTerm.LONG, second.term)          // held only 83 days itself
    }

    @Test
    fun `selling part of a replacement lot takes its share of the adjustment`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 4.0, cost = 400_00, proceeds = 300_00) // -100
        // Replacement lot 2: 10 shares bought Mar 10; 4 of them carry the $100. Sell 6 of them.
        val part = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 8, 1), 6.0, cost = 600_00, proceeds = 900_00)
        val rows = gains(listOf(loss, part), listOf(held(2, LocalDate(2025, 3, 10), 4.0)))
        val fromLot2 = rows.filter { it.sale.id == part.id }
        // The 4 adjusted shares (holding period from 58 days earlier) and the 2 plain ones.
        assertEquals(listOf(4.0, 2.0), fromLot2.map { it.shares })
        assertEquals(listOf(600_00L, 300_00L), fromLot2.map { it.proceeds })
        assertEquals(listOf(500_00L, 200_00L), fromLot2.map { it.costBasis }) // 400 + 100, 200
        assertEquals(listOf(100_00L, 0L), fromLot2.map { it.basisAdjustment })
        assertEquals(LocalDate(2025, 1, 11), fromLot2[0].acquired) // Mar 10 less 58 days
        assertEquals(LocalDate(2025, 3, 10), fromLot2[1].acquired)
        assertEquals(900_00L, fromLot2.sumOf { it.proceeds })
        assertEquals(700_00L, fromLot2.sumOf { it.costBasis })
        assertEquals(listOf("sale-${part.id}-0", "sale-${part.id}-1"), fromLot2.map { it.key })
    }

    @Test
    fun `replacement shares absorb only one wash sale`() {
        val first = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val second = sale(3, LocalDate(2024, 1, 2), LocalDate(2025, 3, 5), 10.0, cost = 1_000_00, proceeds = 900_00)
        val rows = gains(listOf(first, second), listOf(held(2, LocalDate(2025, 3, 3), 10.0)))
        assertEquals(listOf(200_00L, 0L), rows.map { it.washSaleDisallowed })
    }

    @Test
    fun `shares sold before the loss sale are not replacements`() {
        // Lot 2 bought Feb 20 and sold at a gain on Feb 25, before lot 1's loss on Mar 1.
        val gain = sale(2, LocalDate(2025, 2, 20), LocalDate(2025, 2, 25), 10.0, cost = 800_00, proceeds = 850_00)
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val rows = gains(listOf(gain, loss))
        assertEquals(0L, rows.single { it.sale.id == loss.id }.washSaleDisallowed)
    }

    @Test
    fun `lots sold together in one sale are not each other's replacements`() {
        // One FIFO sale of two lots bought 10 days apart, both at a loss.
        val a = sale(1, LocalDate(2025, 2, 1), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val b = sale(2, LocalDate(2025, 2, 11), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        assertEquals(listOf(0L, 0L), gains(listOf(a, b)).map { it.washSaleDisallowed })
    }

    @Test
    fun `a replacement sold at a loss and bought back again washes again`() {
        val first = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)   // -200
        val second = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 4, 1), 10.0, cost = 800_00, proceeds = 750_00)  // -50 -200 = -250
        val rows = gains(listOf(first, second), listOf(held(3, LocalDate(2025, 4, 15), 10.0)))
        assertEquals(listOf(200_00L, 250_00L), rows.map { it.washSaleDisallowed })
        assertEquals(listOf(0L, 0L), rows.map { it.gainLoss })
    }

    @Test
    fun `a wash sale before the report's dates still adjusts a sale inside them`() {
        val loss = sale(1, LocalDate(2024, 6, 1), LocalDate(2024, 12, 20), 10.0, cost = 1_000_00, proceeds = 800_00)
        val later = sale(2, LocalDate(2025, 1, 5), LocalDate(2025, 2, 1), 10.0, cost = 800_00, proceeds = 1_100_00)
        val year2025 = ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))
        val g = gains(listOf(loss, later), range = year2025).single()
        assertEquals(1_000_00L, g.costBasis)
        assertEquals(100_00L, g.gainLoss)
    }

    @Test
    fun `the Form 8949 box follows the term and whether the basis was reported`() {
        val rows = gains(
            listOf(
                sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 1.0, 10_00, 20_00, symbol = "A", covered = true),
                sale(2, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 1.0, 10_00, 20_00, symbol = "B", covered = false),
                sale(3, LocalDate(2020, 1, 2), LocalDate(2025, 3, 1), 1.0, 10_00, 20_00, symbol = "C", covered = true),
                sale(4, LocalDate(2020, 1, 2), LocalDate(2025, 3, 1), 1.0, 10_00, 20_00, symbol = "D", covered = false)
            )
        )
        assertEquals(listOf(Form8949Box.A, Form8949Box.B, Form8949Box.D, Form8949Box.E), rows.map { it.box })
    }

    @Test
    fun `year totals use the adjusted figures`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val gain = sale(5, LocalDate(2020, 1, 2), LocalDate(2025, 3, 1), 1.0, cost = 10_00, proceeds = 30_00)
        val report = buildCapitalGainsReport(allTime, listOf(loss, gain), emptyMap(), listOf(held(2, LocalDate(2025, 3, 10), 5.0)))
        val year = report.years.single()
        assertEquals(-100_00L, year.shortTermGain) // -200 + 100 disallowed
        assertEquals(20_00L, year.longTermGain)
        assertEquals(100_00L, year.washSaleDisallowed)
        assertEquals(100_00L, report.washSaleDisallowed)
        assertTrue(report.totalGain == -80_00L)
    }
}
