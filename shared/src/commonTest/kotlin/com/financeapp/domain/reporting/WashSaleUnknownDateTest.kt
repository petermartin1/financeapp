package com.financeapp.domain.reporting

import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TODO 0.44b: a lot whose purchase date is unknown (made from a legacy holding) carries a
 * placeholder date. Its sales are flagged so the report can warn that their term may be wrong, and
 * the placeholder is never taken as a purchase inside a wash sale's 30-day window.
 */
class WashSaleUnknownDateTest {
    private val allTime = ReportDateRange(LocalDate(1970, 1, 1), LocalDate(2100, 1, 1))
    private var nextSaleId = 1L

    private fun sale(
        lotId: Long, acquired: LocalDate, sold: LocalDate, shares: Double, cost: Long, proceeds: Long,
        dateUnknown: Boolean = false
    ) = LotSale(
        id = nextSaleId++, accountId = 1, symbol = "VTI",
        acquiredDate = acquired.toStoredMillis(), saleDate = sold.toStoredMillis(),
        shares = shares, costBasis = cost, proceeds = proceeds, lotId = lotId, dateUnknown = dateUnknown
    )

    private fun held(lotId: Long, acquired: LocalDate, shares: Double, dateUnknown: Boolean = false) =
        HeldLot(lotId = lotId, accountId = 1, symbol = "VTI", acquiredDate = acquired.toStoredMillis(), shares = shares, dateUnknown = dateUnknown)

    private fun report(sales: List<LotSale>, held: List<HeldLot> = emptyList()) =
        buildCapitalGainsReport(allTime, sales, mapOf(1L to "Brokerage"), held)

    private fun gains(sales: List<LotSale>, held: List<HeldLot> = emptyList()): List<RealizedGain> =
        report(sales, held).years.sortedBy { it.year }.flatMap { it.sales }

    @Test
    fun `a held lot with an unknown date inside the window is not a replacement purchase`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val g = gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0, dateUnknown = true))).single()

        assertEquals(0L, g.washSaleDisallowed)
        assertEquals(-200_00L, g.gainLoss)
        assertEquals(emptyMap(), heldLotWashAdjustments(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0, dateUnknown = true))))
    }

    @Test
    fun `a sold-out lot with an unknown date inside the window is not a replacement either`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val later = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 9, 1), 10.0, cost = 900_00, proceeds = 950_00, dateUnknown = true)

        val (first, second) = gains(listOf(loss, later))

        assertEquals(0L, first.washSaleDisallowed)
        assertEquals(0L, second.basisAdjustment)
    }

    @Test
    fun `a known-date purchase in the window is still matched next to an unknown one`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val g = gains(
            listOf(loss),
            listOf(held(2, LocalDate(2025, 2, 20), 10.0, dateUnknown = true), held(3, LocalDate(2025, 3, 15), 4.0))
        ).single()

        assertEquals(80_00L, g.washSaleDisallowed) // 4 of 10 shares bought back
        assertEquals(LocalDate(2025, 3, 15), g.washReplacements.single().acquired)
    }

    @Test
    fun `a loss on shares from an unknown-date lot can still be a wash sale with a real purchase`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00, dateUnknown = true)
        val g = gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0))).single()

        assertEquals(200_00L, g.washSaleDisallowed)
        assertTrue(g.dateUnknown)
    }

    @Test
    fun `sales from an unknown-date lot are flagged and counted by the report`() {
        val unknown = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 5.0, cost = 500_00, proceeds = 700_00, dateUnknown = true)
        val known = sale(2, LocalDate(2020, 1, 2), LocalDate(2025, 4, 1), 5.0, cost = 500_00, proceeds = 700_00)

        val r = report(listOf(unknown, known))
        val rows = r.years.single().sales

        assertEquals(listOf(true, false), rows.map { it.dateUnknown })
        assertEquals(1, r.unknownDateSales.size)
        assertEquals(1, r.years.single().unknownDateSales.size)
    }

    @Test
    fun `a report with only known dates has nothing to warn about`() {
        val r = report(listOf(sale(1, LocalDate(2020, 1, 2), LocalDate(2025, 4, 1), 5.0, cost = 500_00, proceeds = 700_00)))
        assertTrue(r.unknownDateSales.isEmpty())
        assertFalse(r.years.single().sales.single().dateUnknown)
    }

    @Test
    fun `a holding period carried over from an unknown-date lot is unknown too`() {
        // Loss on unknown-date shares, bought back within 30 days, the replacement sold later:
        // the replacement's holding period includes the unknown one, so its term is uncertain.
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00, dateUnknown = true)
        val replacementSold = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 6, 1), 10.0, cost = 850_00, proceeds = 1_200_00)

        val (_, second) = gains(listOf(loss, replacementSold))

        assertEquals(200_00L, second.basisAdjustment)
        assertTrue(second.dateUnknown)
    }

    @Test
    fun `only the carried-over shares of a partly adjusted sale are flagged`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 4.0, cost = 400_00, proceeds = 300_00, dateUnknown = true)
        val replacementSold = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 6, 1), 10.0, cost = 1_000_00, proceeds = 1_200_00)

        val rows = gains(listOf(loss, replacementSold)).filter { it.sale.lotId == 2L }

        assertEquals(2, rows.size)
        assertEquals(listOf(true, false), rows.map { it.dateUnknown })
        assertEquals(listOf(4.0, 6.0), rows.map { it.shares })
    }
}
