package com.financeapp.domain.reporting

import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TODO 3.6 follow-up: the loss a wash sale disallows goes into the replacement shares' basis, and
 * while those shares are still held the lot must carry it (cost basis and holding period), not
 * only the capital-gains report.
 */
class WashSaleHeldLotsTest {
    private var nextSaleId = 1L

    private fun sale(lotId: Long, acquired: LocalDate, sold: LocalDate, shares: Double, cost: Long, proceeds: Long, symbol: String = "VTI", accountId: Long = 1) =
        LotSale(
            id = nextSaleId++, accountId = accountId, symbol = symbol,
            acquiredDate = acquired.toStoredMillis(), saleDate = sold.toStoredMillis(),
            shares = shares, costBasis = cost, proceeds = proceeds, lotId = lotId
        )

    private fun held(lotId: Long, acquired: LocalDate, shares: Double, symbol: String = "VTI", accountId: Long = 1) =
        HeldLot(lotId = lotId, accountId = accountId, symbol = symbol, acquiredDate = acquired.toStoredMillis(), shares = shares)

    @Test
    fun `a held replacement lot carries the disallowed loss and the sold shares' holding period`() {
        // Bought 2025-01-02, sold 2025-03-01 at a $200 loss (58 days held), bought back 2025-03-10.
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val adj = heldLotWashAdjustments(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0)))
        val a = adj.getValue(2L)
        assertEquals(200_00L, a.adjustment)
        assertEquals(10.0, a.shares)
        assertEquals(LocalDate(2025, 1, 11), a.holdingStart) // 2025-03-10 minus the 58 days held
    }

    @Test
    fun `only the replacement shares are adjusted when the lot is bigger than the sale`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 4.0, cost = 400_00, proceeds = 300_00)
        val a = heldLotWashAdjustments(listOf(loss), listOf(held(2, LocalDate(2025, 3, 10), 10.0))).getValue(2L)
        assertEquals(100_00L, a.adjustment)
        assertEquals(4.0, a.shares)
    }

    @Test
    fun `lots with no wash sale, and gains, carry nothing`() {
        val gain = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 800_00, proceeds = 1_000_00)
        val far = sale(3, LocalDate(2025, 1, 2), LocalDate(2025, 1, 5), 1.0, cost = 100_00, proceeds = 50_00, symbol = "BND")
        val adj = heldLotWashAdjustments(listOf(gain, far), listOf(held(2, LocalDate(2025, 3, 10), 10.0), held(4, LocalDate(2025, 6, 1), 1.0, symbol = "BND")))
        assertTrue(adj.isEmpty(), adj.toString())
    }

    @Test
    fun `once the replacement shares are sold their adjustment leaves with them`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        // Lot 2 bought 10 on 2025-03-10; 6 sold later (they take the adjustment first), 4 still held.
        val later = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 9, 1), 6.0, cost = 480_00, proceeds = 600_00)
        val a = heldLotWashAdjustments(listOf(loss, later), listOf(held(2, LocalDate(2025, 3, 10), 4.0))).getValue(2L)
        assertEquals(80_00L, a.adjustment) // 200 * 4/10 left on the 4 held shares
        assertEquals(4.0, a.shares)
    }

    @Test
    fun `a holding's adjustment is the sum of its lots'`() {
        // Two loss sales of 5 each, each bought back into a different lot of the same holding 7.
        val l1 = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 5.0, cost = 500_00, proceeds = 400_00)
        val l2 = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 5.0, cost = 500_00, proceeds = 450_00)
        val lots = listOf(
            held(2, LocalDate(2025, 3, 10), 5.0).copy(holdingId = 7),
            held(3, LocalDate(2025, 3, 11), 5.0).copy(holdingId = 7),
            held(4, LocalDate(2025, 6, 1), 5.0, symbol = "BND").copy(holdingId = 8)
        )
        assertEquals(mapOf(7L to 150_00L), holdingWashAdjustments(listOf(l1, l2), lots))
    }

    @Test
    fun `a lot sold out entirely has no entry`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val later = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 9, 1), 10.0, cost = 800_00, proceeds = 900_00)
        assertTrue(heldLotWashAdjustments(listOf(loss, later), emptyList()).isEmpty())
    }

    @Test
    fun `the held adjustment matches what the report later charges when the lot is sold`() {
        val loss = sale(1, LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), 10.0, cost = 1_000_00, proceeds = 800_00)
        val heldNow = held(2, LocalDate(2025, 3, 10), 10.0)
        val beforeSale = heldLotWashAdjustments(listOf(loss), listOf(heldNow)).getValue(2L).adjustment
        val sellAll = sale(2, LocalDate(2025, 3, 10), LocalDate(2025, 12, 1), 10.0, cost = 800_00, proceeds = 900_00)
        val row = realizedGainsWithWashSales(listOf(loss, sellAll), emptyList(), emptyMap()).last()
        assertEquals(beforeSale, row.basisAdjustment)
    }
}
