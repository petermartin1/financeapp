package com.financeapp.ui.investments

import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.reporting.HeldLotWashAdjustment
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** TODO 3.6 follow-up: a lot's gain is measured against its basis including any wash-sale adjustment. */
class LotAnalyticsBuilderTest {
    private fun lot(id: Long, shares: Double, cost: Long) =
        HoldingLot(id = id, holdingId = 1, acquiredDate = 0L, purpose = null, shares = shares, costBasis = cost)

    @Test
    fun `a lot with no adjustment is valued against its own cost`() {
        val a = buildLotAnalytics(listOf(lot(1, 2.0, 150_00)), currentPrice = 100_00).single()
        assertEquals(200_00L, a.marketValue)
        assertEquals(50_00L, a.gainLoss)
        assertEquals(0L, a.washSaleAdjustment)
        assertEquals(150_00L, a.adjustedCostBasis)
        assertNull(a.washHoldingStart)
    }

    @Test
    fun `a wash-sale adjustment raises the basis the gain is measured from`() {
        val adj = mapOf(1L to HeldLotWashAdjustment(10.0, 200_00, LocalDate(2025, 1, 11)))
        val a = buildLotAnalytics(listOf(lot(1, 10.0, 800_00)), currentPrice = 90_00, washAdjustments = adj).single()
        assertEquals(900_00L, a.marketValue)
        assertEquals(1_000_00L, a.adjustedCostBasis)
        assertEquals(-100_00L, a.gainLoss)
        assertEquals(-10.0, a.gainLossPercent!!, 1e-9)
        assertEquals(200_00L, a.washSaleAdjustment)
        assertEquals(LocalDate(2025, 1, 11), a.washHoldingStart)
    }

    @Test
    fun `without a price the adjustment still shows but there is no gain`() {
        val adj = mapOf(1L to HeldLotWashAdjustment(10.0, 200_00, LocalDate(2025, 1, 11)))
        val a = buildLotAnalytics(listOf(lot(1, 10.0, 800_00)), currentPrice = null, washAdjustments = adj).single()
        assertNull(a.gainLoss)
        assertEquals(1_000_00L, a.adjustedCostBasis)
    }
}
