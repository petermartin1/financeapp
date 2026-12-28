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
    val notes: String? = null,
    /**
     * The real purchase date isn't known (TODO 0.44b): the lot was made from a holding recorded
     * before lots existed, and [acquiredDate] is a placeholder until the user enters the date.
     */
    val dateUnknown: Boolean = false,
    /** The broker reports these shares' basis to the IRS (TODO 3.6): a sale from the lot starts with [LotSale.covered] set to this. */
    val covered: Boolean = false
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
    val covered: Boolean = false,
    /** No Form 1099-B was issued for the sale (Form 8949 box C or F, TODO 3.6). Never true together with [covered]. */
    val noForm1099B: Boolean = false,
    /** The lot's purchase date was unknown when sold (TODO 0.44b), so [acquiredDate] and the term may be wrong. */
    val dateUnknown: Boolean = false,
    /**
     * The sale was made in a tax-advantaged account (IRA/401k, TODO 3.6), so it isn't taxable. Read
     * from the account when loaded, not stored on the sale.
     */
    val taxAdvantaged: Boolean = false,
    /**
     * Today's shares per share sold: 2.0 when the stock has split 2-for-1 since the sale. Read from
     * the recorded splits when loaded, not stored on the sale.
     */
    val splitFactor: Double = 1.0,
    /**
     * The symbols the user treats as substantially identical to [symbol] for wash sales, itself
     * included, each with that symbol's own [splitFactor] since the sale (TODO 3.6). Empty when none
     * are declared. Read when loaded, not stored on the sale.
     */
    val identicalSymbols: Map<String, Double> = emptyMap()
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
    val shares: Double,
    /** The holding the lot belongs to, for totalling adjustments per holding. */
    val holdingId: Long = 0,
    /** Its purchase date is a placeholder (TODO 0.44b), so it is never taken as a wash-sale replacement. */
    val dateUnknown: Boolean = false,
    /** Held in a tax-advantaged account (IRA/401k, TODO 3.6): a wash-sale loss it replaces is lost for good. */
    val taxAdvantaged: Boolean = false
)

data class LotAnalytics(
    val lot: HoldingLot,
    val marketValue: Long?,
    /** Market value minus [adjustedCostBasis]; null without a price. */
    val gainLoss: Long?,
    val gainLossPercent: Double?,
    /** Loss disallowed by a wash sale and carried in this lot's basis (TODO 3.6), in cents; 0 when none. */
    val washSaleAdjustment: Long = 0,
    /** Where the adjusted shares' holding period starts, when a wash sale carried one over. */
    val washHoldingStart: LocalDate? = null
) {
    /** The lot's tax basis: what was paid plus any wash-sale adjustment, in cents. */
    val adjustedCostBasis: Long get() = lot.costBasis + washSaleAdjustment
}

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
    val accountName: String,
    /** Loss disallowed by wash sales and carried in this holding's lots' basis (TODO 3.6), in cents. */
    val washSaleAdjustment: Long = 0,
    /** The price was typed in by hand, so automatic quotes skip this symbol until cleared (TODO 0.44a). */
    val isManualPrice: Boolean = false,
    /** Some of its shares have an unknown purchase date (TODO 0.44b): a flagged lot, or legacy shares not yet in lots. */
    val hasUnknownLotDate: Boolean = false
) {
    /** The holding's tax basis: what was paid plus any wash-sale adjustment, in cents. */
    val adjustedCostBasis: Long get() = holding.costBasis + washSaleAdjustment

    // Null when the current price is unknown — callers should render "—",
    // never treat a missing quote as $0 (which would imply a -100% loss).
    val marketValue: Long?
        get() = currentPrice?.let { kotlin.math.round(holding.shares * it).toLong() }

    val gainLoss: Long?
        get() = marketValue?.let { it - adjustedCostBasis }

    val gainLossPercent: Double?
        get() {
            val gl = gainLoss ?: return null
            return if (adjustedCostBasis > 0) (gl.toDouble() / adjustedCostBasis) * 100 else 0.0
        }
}

data class PortfolioSummary(
    val holdings: List<HoldingWithPrice>,
    val totalCostBasis: Long,
    val totalMarketValue: Long,
    val totalGainLoss: Long,
    val totalGainLossPercent: Double,
    /** Open short sales; what is owed on them is off [totalMarketValue], but not in [totalCostBasis] (TODO 3.7). */
    val shorts: List<ShortPosition> = emptyList()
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
    /** Borrowed shares sold short into the account's cash (TODO 3.7); the shares are owed until covered. */
    SELL_SHORT,
    /** Shares bought with the account's cash to cover the oldest open short sales (TODO 3.7). */
    BUY_TO_COVER,
    /** Dividend, interest or capital-gain distribution paid into the cash. */
    INCOME,
    /** Income used straight away to buy more of the security. */
    REINVEST,
    /** Plain cash movement: deposit, withdrawal, fee. */
    CASH,
    /** Stock split (TODO 3.7): lots held before it get [ImportedInvestmentTransaction.splitRatio] times the shares, same cost. */
    SPLIT,
    /** Return of capital (TODO 3.7): cash paid that lowers the cost basis of the shares held instead of being income. */
    RETURN_OF_CAPITAL,
    /** Shares moved into the account in kind (TODO 3.7): a new lot at the given cost, no cash. */
    SHARES_IN,
    /** Shares moved out of the account in kind (TODO 3.7): oldest lots leave first, no cash and no sale. */
    SHARES_OUT,
    /**
     * Cash or shares moved between sub-accounts (cash, margin, short) of the same brokerage
     * account (OFX JRNLFUND/JRNLSEC, TODO 3.7). The app keeps one cash balance and one holding per
     * security per account, so it changes neither: it is listed in the register with no amount,
     * its [ImportedInvestmentTransaction.memo] saying what moved.
     */
    JOURNAL
}

/**
 * One row of an imported brokerage statement (OFX INVSTMTRS or QIF !Type:Invst). [amount] is in
 * cents: for BUY the total cost paid (positive, fees included), for SELL the net proceeds
 * (positive), for SELL_SHORT and BUY_TO_COVER the same as SELL and BUY, for INCOME and REINVEST the income, for CASH the signed change to the cash, for
 * RETURN_OF_CAPITAL the cash paid, for SPLIT any cash paid in lieu of a fractional share (else 0),
 * for SHARES_IN the total cost basis of the shares and for SHARES_OUT 0. [symbol] is the ticker,
 * or the CUSIP when the file gives no ticker (the security's name in a QIF file without a
 * security list); null for rows with no security. For SPLIT, [shares] is the share count the file
 * says is held after the split (0 when it doesn't say).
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
    val memo: String? = null,
    /** SPLIT only: new shares per old share (2.0 for 2-for-1, 0.5 for 1-for-2). */
    val splitRatio: Double? = null,
    /** SHARES_IN only: when the shares were first bought, if the file says; else [date]. */
    val acquiredDate: LocalDate? = null,
    /** The id older versions gave this row because they misread the file; only for finding duplicates. */
    val legacyFitId: String? = null,
    /** A brokerage's own download lists only what has happened; a QIF file marks each row (TODO 5.9). */
    val isCleared: Boolean = true
)

/** A split ratio as people say it: 2.0 is "2-for-1", 0.5 is "1-for-2", 1.5 is "3-for-2". */
fun formatSplitRatio(ratio: Double): String {
    // The smallest whole new:old pair that gives the ratio (to 1e-6), up to 1000 old shares.
    for (old in 1..1000) {
        val new = ratio * old
        val whole = kotlin.math.round(new)
        if (whole >= 1 && kotlin.math.abs(new - whole) < 1e-6 * old) return "${whole.toLong()}-for-$old"
    }
    return java.math.BigDecimal(ratio).setScale(6, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "-for-1"
}

/** Reads back what [formatSplitRatio] wrote ("3-for-2" is 1.5); null for anything else. */
fun parseSplitRatio(text: String): Double? {
    val parts = text.split("-for-")
    if (parts.size != 2) return null
    val new = parts[0].toDoubleOrNull() ?: return null
    val old = parts[1].toDoubleOrNull() ?: return null
    return (new / old).takeIf { it > 0.0 && it.isFinite() }
}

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
