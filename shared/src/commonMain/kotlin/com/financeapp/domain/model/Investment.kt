package com.financeapp.domain.model

data class Holding(
    val id: Long = 0,
    val accountId: Long,
    val symbol: String,
    val name: String?,
    val shares: Double,
    val costBasis: Long  // in cents
)

data class HoldingLot(
    val id: Long = 0,
    val holdingId: Long,
    val acquiredDate: Long,
    val purpose: String?,
    val shares: Double,
    val costBasis: Long,
    val notes: String? = null
)

/**
 * The shares one sale took from one lot (TODO 3.1). A sale that spans several lots is several of
 * these with the same [saleDate]; the proceeds are split across them by shares, to the cent.
 */
data class LotSale(
    val id: Long = 0,
    val accountId: Long,
    val symbol: String,
    val acquiredDate: Long,
    val saleDate: Long,
    val shares: Double,
    val costBasis: Long,  // in cents
    val proceeds: Long,   // in cents
    val lotPurpose: String? = null
) {
    /** Realized gain (negative for a loss), in cents. */
    val gainLoss: Long get() = proceeds - costBasis
}

data class LotAnalytics(
    val lot: HoldingLot,
    val marketValue: Long?,
    val gainLoss: Long?,
    val gainLossPercent: Double?
)

data class SecurityPrice(
    val id: Long = 0,
    val symbol: String,
    val date: Long,  // timestamp
    val price: Long,  // in cents
    val previousClose: Long? = null  // in cents: the prior session's close, when the quote source gave one
)

data class HoldingWithPrice(
    val holding: Holding,
    val currentPrice: Long?,  // in cents, null if no price available
    val accountName: String
) {
    // Null when the current price is unknown — callers should render "—",
    // never treat a missing quote as $0 (which would imply a -100% loss).
    val marketValue: Long?
        get() = currentPrice?.let { kotlin.math.round(holding.shares * it).toLong() }

    val gainLoss: Long?
        get() = marketValue?.let { it - holding.costBasis }

    val gainLossPercent: Double?
        get() {
            val gl = gainLoss ?: return null
            return if (holding.costBasis > 0) (gl.toDouble() / holding.costBasis) * 100 else 0.0
        }
}

data class PortfolioSummary(
    val holdings: List<HoldingWithPrice>,
    val totalCostBasis: Long,
    val totalMarketValue: Long,
    val totalGainLoss: Long,
    val totalGainLossPercent: Double
)

data class AssetAllocation(
    val symbol: String,
    val name: String?,
    val marketValue: Long,
    val percentage: Double
)
