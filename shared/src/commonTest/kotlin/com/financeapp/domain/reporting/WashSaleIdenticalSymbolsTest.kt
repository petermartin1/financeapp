package com.financeapp.domain.reporting

import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.WashSaleReplacement
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** TODO 3.6: symbols the user declared substantially identical count as the same security for wash sales. */
class WashSaleIdenticalSymbolsTest {
    private val funds = mapOf("VOO" to 1.0, "IVV" to 1.0)

    private fun sale(
        id: Long, symbol: String, bought: LocalDate, sold: LocalDate, shares: Double, cost: Long, proceeds: Long,
        lot: Long? = id, account: Long = 1, splitFactor: Double = 1.0, identical: Map<String, Double> = funds
    ) = LotSale(
        id = id, accountId = account, symbol = symbol, acquiredDate = bought.toStoredMillis(), saleDate = sold.toStoredMillis(),
        shares = shares, costBasis = cost, proceeds = proceeds, lotId = lot, splitFactor = splitFactor, identicalSymbols = identical
    )

    private fun held(lot: Long, symbol: String, bought: LocalDate, shares: Double, account: Long = 1, ira: Boolean = false) =
        HeldLot(lotId = lot, accountId = account, symbol = symbol, acquiredDate = bought.toStoredMillis(), shares = shares, taxAdvantaged = ira)

    private fun gains(sales: List<LotSale>, lots: List<HeldLot>) = realizedGainsWithWashSales(sales, lots, emptyMap())

    private val bought = LocalDate(2025, 1, 2)
    private val sold = LocalDate(2025, 3, 3)

    /** 10 VOO sold at a $200 loss. */
    private fun loss(identical: Map<String, Double> = funds, splitFactor: Double = 1.0, lot: Long? = 1L) =
        sale(1, "VOO", bought, sold, 10.0, 1_000_00, 800_00, lot = lot, splitFactor = splitFactor, identical = identical)

    @Test
    fun `another symbol is not a replacement when nothing is declared`() {
        val lots = listOf(held(2, "IVV", LocalDate(2025, 3, 10), 10.0))
        assertEquals(0L, gains(listOf(loss(identical = emptyMap())), lots).single().washSaleDisallowed)
        assertEquals(emptyMap(), heldLotWashAdjustments(listOf(loss(identical = emptyMap())), lots))
    }

    @Test
    fun `a declared symbol bought in another account disallows the loss and carries it on its lot`() {
        val lots = listOf(held(2, "IVV", LocalDate(2025, 3, 10), 10.0, account = 2), held(3, "BND", LocalDate(2025, 3, 5), 10.0))
        val row = gains(listOf(loss()), lots).single()
        assertEquals(200_00L, row.washSaleDisallowed)
        assertEquals(0L, row.gainLoss)
        assertEquals(listOf(WashSaleReplacement(2, LocalDate(2025, 3, 10), 10.0, 200_00, symbol = "IVV")), row.washReplacements)
        // 60 days held, carried back from the purchase on March 10.
        assertEquals(
            mapOf(2L to HeldLotWashAdjustment(10.0, 200_00, LocalDate(2025, 1, 9))),
            heldLotWashAdjustments(listOf(loss()), lots)
        )
    }

    @Test
    fun `a declared symbol bought back in an IRA loses the loss for good`() {
        val lots = listOf(held(2, "IVV", LocalDate(2025, 3, 10), 4.0, account = 2, ira = true))
        val row = gains(listOf(loss()), lots).single()
        assertEquals(80_00L, row.washSaleDisallowed)
        assertEquals(80_00L, row.permanentlyDisallowed)
        assertEquals(emptyMap(), heldLotWashAdjustments(listOf(loss()), lots))
    }

    @Test
    fun `replacements are taken in purchase order whichever symbol they are`() {
        val lots = listOf(held(2, "VOO", LocalDate(2025, 3, 20), 10.0), held(3, "IVV", LocalDate(2025, 3, 10), 4.0))
        val row = gains(listOf(loss()), lots).single()
        assertEquals(listOf("IVV" to 80_00L, null to 120_00L), row.washReplacements.map { it.symbol to it.disallowed })
        assertEquals(listOf(4.0, 6.0), row.washReplacements.map { it.shares })
    }

    @Test
    fun `the adjustment comes off when the identical shares are sold, and can wash back again`() {
        val sales = listOf(
            loss(),
            sale(2, "IVV", LocalDate(2025, 3, 10), LocalDate(2025, 6, 2), 10.0, 900_00, 700_00)
        )
        val rows = gains(sales, listOf(held(3, "VOO", LocalDate(2025, 6, 10), 10.0)))
        assertEquals(listOf(1_000_00L, 1_100_00L), rows.map { it.costBasis })
        assertEquals(listOf(200_00L, 400_00L), rows.map { it.washSaleDisallowed })
        assertEquals("VOO", rows[1].washReplacements.single().symbol)
    }

    @Test
    fun `shares are matched one for one as of the sale when the sold symbol split since`() {
        // VOO split 2-for-1 later: the 10 sold are 20 of today's VOO, but still 10 shares against 10 IVV.
        val split = mapOf("VOO" to 2.0, "IVV" to 1.0)
        val lots = listOf(held(2, "IVV", LocalDate(2025, 3, 10), 10.0))
        val row = gains(listOf(loss(identical = split, splitFactor = 2.0)), lots).single()
        assertEquals(200_00L, row.washSaleDisallowed)
        assertEquals(10.0, row.washReplacements.single().shares)
        assertEquals(10.0, heldLotWashAdjustments(listOf(loss(identical = split, splitFactor = 2.0)), lots).getValue(2).shares)
    }

    @Test
    fun `shares are matched one for one as of the sale when the bought symbol split since`() {
        // IVV split 2-for-1 later: the lot's 20 shares are the 10 bought back.
        val split = mapOf("VOO" to 1.0, "IVV" to 2.0)
        val lots = listOf(held(2, "IVV", LocalDate(2025, 3, 10), 20.0))
        val row = gains(listOf(loss(identical = split)), lots).single()
        assertEquals(200_00L, row.washSaleDisallowed)
        assertEquals(10.0, row.washReplacements.single().shares)
        assertEquals(20.0, heldLotWashAdjustments(listOf(loss(identical = split)), lots).getValue(2).shares)
        // Half as many bought back: half the loss.
        assertEquals(100_00L, gains(listOf(loss(identical = split)), listOf(held(2, "IVV", LocalDate(2025, 3, 10), 10.0))).single().washSaleDisallowed)
    }

    @Test
    fun `a sale with no lot link still matches an identical symbol bought the same day in the same account`() {
        // Same symbol, same day, same account is taken as the lot's own rest; another symbol can't be.
        val window = LocalDate(2025, 2, 20)
        val sale = sale(1, "VOO", window, sold, 10.0, 1_000_00, 800_00, lot = null)
        assertEquals(0L, gains(listOf(sale), listOf(held(2, "VOO", window, 10.0))).single().washSaleDisallowed)
        assertEquals(200_00L, gains(listOf(sale), listOf(held(2, "IVV", window, 10.0))).single().washSaleDisallowed)
    }
}
