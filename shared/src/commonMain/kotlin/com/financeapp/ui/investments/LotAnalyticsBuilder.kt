package com.financeapp.ui.investments

import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.LotAnalytics
import com.financeapp.domain.reporting.HeldLotWashAdjustment

/**
 * Values each lot at [currentPrice] (cents per share; null when there's no quote). A lot named in
 * [washAdjustments] has its gain measured from its basis including the wash-sale adjustment
 * (TODO 3.6), the same basis the capital-gains report will use when it is sold.
 */
fun buildLotAnalytics(
    lots: List<HoldingLot>,
    currentPrice: Long?,
    washAdjustments: Map<Long, HeldLotWashAdjustment> = emptyMap()
): List<LotAnalytics> = lots.map { lot ->
    val wash = washAdjustments[lot.id]
    val adjustment = wash?.adjustment ?: 0L
    val basis = lot.costBasis + adjustment
    val marketValue = currentPrice?.let { kotlin.math.round(lot.shares * it).toLong() }
    val gainLoss = marketValue?.minus(basis)
    val percent = if (gainLoss != null && basis != 0L) (gainLoss.toDouble() / basis) * 100 else null
    LotAnalytics(
        lot = lot,
        marketValue = marketValue,
        gainLoss = gainLoss,
        gainLossPercent = percent,
        washSaleAdjustment = adjustment,
        washHoldingStart = wash?.holdingStart
    )
}
