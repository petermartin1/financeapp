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
 * TODO 3.6 (IRA part): a loss sold in a taxable account and bought back within 30 days in a
 * tax-advantaged account (IRA/401k) is still a wash sale (code W), but the loss is disallowed for
 * good (Rev. Rul. 2008-5): it is not added to the replacement shares' basis and their holding period
 * doesn't carry over. Sales inside a tax-advantaged account aren't taxable: they are left out of the
 * report and never make a wash sale.
 */
class WashSaleTaxAdvantagedTest {
    private val allTime = ReportDateRange(LocalDate(1970, 1, 1), LocalDate(2100, 1, 1))
    private var nextSaleId = 1L
    private val ira = 2L

    private fun sale(
        lotId: Long,
        acquired: LocalDate,
        sold: LocalDate,
        shares: Double,
        cost: Long,
        proceeds: Long,
        accountId: Long = 1,
        taxAdvantaged: Boolean = accountId == ira
    ) = LotSale(
        id = nextSaleId++, accountId = accountId, symbol = "VTI",
        acquiredDate = acquired.toStoredMillis(), saleDate = sold.toStoredMillis(),
        shares = shares, costBasis = cost, proceeds = proceeds, lotId = lotId, taxAdvantaged = taxAdvantaged
    )

    private fun held(lotId: Long, acquired: LocalDate, shares: Double, accountId: Long = 1, holdingId: Long = lotId) =
        HeldLot(
            lotId = lotId, accountId = accountId, symbol = "VTI", acquiredDate = acquired.toStoredMillis(),
            shares = shares, holdingId = holdingId, taxAdvantaged = accountId == ira
        )

    private fun report(sales: List<LotSale>, held: List<HeldLot> = emptyList()) =
        buildCapitalGainsReport(allTime, sales, mapOf(1L to "Brokerage", ira to "IRA"), held)

    private fun gains(sales: List<LotSale>, held: List<HeldLot> = emptyList()): List<RealizedGain> =
        report(sales, held).years.sortedBy { it.year }.flatMap { it.sales }

    @Test
    fun `a loss bought back in an IRA is disallowed for good, with no basis or holding period carried over`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val iraLot = held(2, LocalDate(2025, 3, 10), 10.0, accountId = ira)

        val g = gains(listOf(loss), listOf(iraLot)).single()
        assertEquals("W", g.code)
        assertEquals(200_00L, g.washSaleDisallowed)
        assertEquals(0L, g.gainLoss)
        assertEquals(200_00L, g.permanentlyDisallowed)
        val replacement = g.washReplacements.single()
        assertTrue(replacement.permanent)
        assertEquals(ira, replacement.accountId)
        assertEquals(200_00L, replacement.disallowed)

        assertEquals(emptyMap(), heldLotWashAdjustments(listOf(loss), listOf(iraLot)))
        assertEquals(emptyMap(), holdingWashAdjustments(listOf(loss), listOf(iraLot)))
    }

    @Test
    fun `a loss bought back in a taxable account is not permanently disallowed`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val g = gains(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0))).single()
        assertEquals(200_00L, g.washSaleDisallowed)
        assertEquals(0L, g.permanentlyDisallowed)
        assertFalse(g.washReplacements.single().permanent)
    }

    @Test
    fun `a loss bought back partly in an IRA and partly in a taxable account splits the disallowed loss`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val taxable = held(2, LocalDate(2025, 3, 5), 4.0)
        val iraLot = held(3, LocalDate(2025, 3, 10), 6.0, accountId = ira)

        val g = gains(listOf(loss), listOf(taxable, iraLot)).single()
        assertEquals(200_00L, g.washSaleDisallowed)
        assertEquals(120_00L, g.permanentlyDisallowed)
        val adjustments = heldLotWashAdjustments(listOf(loss), listOf(taxable, iraLot))
        assertEquals(setOf(2L), adjustments.keys)
        assertEquals(80_00L, adjustments.getValue(2L).adjustment)
        assertEquals(4.0, adjustments.getValue(2L).shares)
    }

    @Test
    fun `IRA shares that replaced one loss cannot replace another`() {
        val first = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val second = sale(4, LocalDate(2024, 1, 2), LocalDate(2025, 3, 15), 10.0, cost = 1_000_00, proceeds = 900_00)
        val iraLot = held(2, LocalDate(2025, 3, 10), 10.0, accountId = ira)

        val rows = gains(listOf(first, second), listOf(iraLot))
        assertEquals(listOf(200_00L, 0L), rows.map { it.washSaleDisallowed })
    }

    @Test
    fun `a sale inside an IRA is not taxable and is left out of the report`() {
        val iraGain = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 1_500_00, accountId = ira)
        val taxable = sale(2, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 1.0, cost = 100_00, proceeds = 150_00)

        val r = report(listOf(iraGain, taxable))
        assertEquals(listOf(taxable.id), r.years.flatMap { it.sales }.map { it.sale.id })
        assertEquals(50_00L, r.totalGain)
        assertEquals(1, r.taxAdvantagedSalesLeftOut)
    }

    @Test
    fun `only tax-advantaged sales in the report's dates are counted as left out`() {
        val inRange = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 1.0, cost = 100_00, proceeds = 150_00, accountId = ira)
        val outOfRange = sale(2, LocalDate(2024, 1, 2), LocalDate(2023, 3, 1), 1.0, cost = 100_00, proceeds = 150_00, accountId = ira)
        val r = buildCapitalGainsReport(
            ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)), listOf(inRange, outOfRange), emptyMap()
        )
        assertTrue(r.years.isEmpty())
        assertEquals(1, r.taxAdvantagedSalesLeftOut)
    }

    @Test
    fun `a loss inside an IRA bought back in a taxable account is no wash sale and adjusts nothing`() {
        val iraLoss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00, accountId = ira)
        val taxable = held(2, LocalDate(2025, 3, 10), 10.0)

        assertTrue(gains(listOf(iraLoss), listOf(taxable)).isEmpty())
        assertEquals(emptyMap(), heldLotWashAdjustments(listOf(iraLoss), listOf(taxable)))
        // The taxable shares are still free to replace a later taxable loss.
        val later = sale(3, LocalDate(2024, 1, 2), LocalDate(2025, 3, 20), 10.0, cost = 1_000_00, proceeds = 900_00)
        assertEquals(100_00L, gains(listOf(iraLoss, later), listOf(taxable)).single().washSaleDisallowed)
    }

    @Test
    fun `selling IRA replacement shares neither reports them nor breaks the replay`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val iraSale = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 6, 1), 10.0, cost = 700_00, proceeds = 650_00, accountId = ira)

        val r = report(listOf(loss, iraSale))
        assertEquals(listOf(loss.id), r.years.flatMap { it.sales }.map { it.sale.id })
        assertEquals(200_00L, r.years.flatMap { it.sales }.single().permanentlyDisallowed)
        assertEquals(200_00L, r.washSalePermanentlyDisallowed)
    }

    @Test
    fun `the CSV gives the permanently disallowed part of each wash sale`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val csv = capitalGainsCsv(report(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0, accountId = ira))))
        val lines = csv.lines()
        assertEquals(
            "Tax year,Term,Symbol,Account,Shares,Acquired,Sold,Proceeds,Cost basis,Gain or loss,Form 8949 box,Code,Adjustment,Permanently disallowed",
            lines[0]
        )
        assertEquals("2025,Long-term,VTI,Brokerage,10,2024-01-02,2025-03-01,800.00,1000.00,0.00,E,W,200.00,200.00", lines[1])
        assertTrue(lines.any { it.startsWith("Net gain or loss,") && it.endsWith(",200.00,200.00") }, csv)
    }

    @Test
    fun `TXF reports the whole disallowed loss with the sale, as Form 8949 does`() {
        val loss = sale(1, LocalDate(2024, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val txf = capitalGainsTxf(report(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0, accountId = ira))), LocalDate(2026, 1, 1))
        assertTrue(txf.contains("D01/02/2024\r\nD03/01/2025\r\n$1000.00\r\n$800.00\r\n$200.00\r\n^"), txf)
    }
}
