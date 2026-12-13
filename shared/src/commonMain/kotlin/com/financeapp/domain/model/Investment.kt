package com.financeapp.domain.model

import kotlinx.datetime.LocalDate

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
    val lotPurpose: String? = null,
    /**
     * The sale this row belongs to: every row of one sale has the same id (TODO 3.5). Null for a
     * sale recorded before undo support, which is then a sale of its own.
     */
    val saleGroupId: Long? = null,
    /** The "Sell SYMBOL" cash credit written with the sale, if the proceeds were deposited (TODO 3.5). */
    val cashTransactionId: Long? = null,
    /** The lot the shares came from (TODO 3.5); null for a sale recorded before undo support. */
    val lotId: Long? = null,
    /**
     * Whether the broker reported this sale's cost basis to the IRS (a "covered" security, Form
     * 8949 box A or D). Off by default, so the sale goes in box B or E until the user checks their
     * Form 1099-B and says otherwise (TODO 3.6).
     */
    val covered: Boolean = false
) {
    /** Realized gain (negative for a loss), in cents. */
    val gainLoss: Long get() = proceeds - costBasis
}

/**
 * A purchase lot still held, with its holding's account and symbol (TODO 3.6): together with the
 * recorded sales these are every purchase, which the wash-sale rule matches against.
 */
data class HeldLot(
    val lotId: Long,
    val accountId: Long,
    val symbol: String,
    val acquiredDate: Long,
    val shares: Double
)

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

/** What one row of a brokerage statement did (TODO 3.3). */
enum class InvestmentAction {
    /** Shares bought with the account's cash. */
    BUY,
    /** Shares sold into the account's cash. */
    SELL,
    /** Dividend, interest or capital-gain distribution paid into the cash. */
    INCOME,
    /** Income used straight away to buy more of the security. */
    REINVEST,
    /** Plain cash movement: deposit, withdrawal, fee. */
    CASH
}

/**
 * One row of an imported brokerage statement (OFX INVSTMTRS). [amount] is in cents: for BUY the
 * total cost paid (positive, fees included), for SELL the net proceeds (positive), for INCOME and
 * REINVEST the income, and for CASH the signed change to the cash. [symbol] is the ticker, or the
 * CUSIP when the file gives no ticker; null for rows with no security.
 */
data class ImportedInvestmentTransaction(
    val fitId: String,
    val date: LocalDate,
    val action: InvestmentAction,
    val symbol: String?,
    val securityName: String?,
    val shares: Double,
    val amount: Long,
    /** OFX INCOMETYPE (DIV, INTEREST, CGLONG, CGSHORT, MISC) for INCOME and REINVEST rows. */
    val incomeType: String? = null,
    val memo: String? = null
)

/**
 * What importing brokerage rows did. [notApplied] explains each row that couldn't be applied (such
 * as a sale of more shares than were held); those rows wrote nothing, so importing the statement
 * again once the earlier history is entered applies them.
 */
data class InvestmentImportResult(
    val imported: Int,
    val duplicates: Int,
    val notApplied: List<String> = emptyList()
)
