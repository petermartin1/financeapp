package com.financeapp.domain.model

/**
 * Shares sold short (TODO 3.7): borrowed and sold, to be bought back later. [shares] and [proceeds]
 * are the part still open, in today's shares; both are 0 once it is fully covered.
 */
data class ShortSale(
    val id: Long = 0,
    val accountId: Long,
    val symbol: String,
    val name: String?,
    val openedDate: Long,
    val shares: Double,
    val proceeds: Long, // in cents, after fees
    /** What was sold short to begin with, as the file gave it. */
    val soldShares: Double = shares,
    val soldProceeds: Long = proceeds
) {
    val isOpen: Boolean get() = shares > 0.0
}

/** An account's open short sales of one symbol: what buying the shares back would cost is owed. */
data class ShortPosition(
    val accountId: Long,
    val accountName: String,
    val symbol: String,
    val name: String?,
    val shortSales: List<ShortSale>,
    val currentPrice: Long?, // in cents, null if no price available
    val isManualPrice: Boolean = false,
    /** The same symbol is also held (short against the box), which has tax rules the app doesn't apply. */
    val alsoHeld: Boolean = false
) {
    val shares: Double get() = shortSales.sumOf { it.shares }
    /** What the open shares were sold for, in cents. */
    val proceeds: Long get() = shortSales.sumOf { it.proceeds }

    /** What buying the shares back costs at the current price; null when there is no price. */
    val marketValue: Long? get() = currentPrice?.let { price -> shortSales.sumOf { kotlin.math.round(it.shares * price).toLong() } }

    /** What is owed, in cents: [marketValue], else what the shares were sold for, as an unpriced holding counts at cost. */
    val liability: Long get() = marketValue ?: proceeds

    val gainLoss: Long? get() = marketValue?.let { proceeds - it }
}

/** Everything an account's investments are worth: the shares held, less what is owed on short sales. */
data class Positions(val holdings: List<HoldingWithPrice>, val shorts: List<ShortPosition> = emptyList())

/** A realized gain that isn't the sale of a lot. */
enum class OtherGainKind {
    /** Shares bought to cover a short sale. */
    COVER,
    /** The part of a return of capital above the cost of a lot; no shares are sold. */
    RETOFCAP
}

/**
 * One realized gain that isn't the sale of a lot (TODO 3.7). For a [OtherGainKind.COVER], the part of
 * a buy to cover matched to one short sale: [proceeds] is what the short sale brought and
 * [costBasis] what buying the shares back cost. For a [OtherGainKind.RETOFCAP], [proceeds] is the
 * excess over the lot's cost and [costBasis] is 0.
 */
data class OtherGain(
    val id: Long = 0,
    val accountId: Long,
    val symbol: String,
    val kind: OtherGainKind,
    /** When the short sale was opened, or the lot bought. */
    val startDate: Long,
    /** When the short was covered, or the return of capital paid. */
    val gainDate: Long,
    val shares: Double,
    val proceeds: Long,
    val costBasis: Long,
    /** The [ShortSale] covered, or the lot. */
    val sourceId: Long,
    /** Shared by the rows of one cover or payment. */
    val groupId: Long? = null,
    val covered: Boolean = false,
    /** As [LotSale.noForm1099B]; a return of capital starts with it set, as it usually isn't on the form. */
    val noForm1099B: Boolean = false,
    /** The lot's purchase date is a placeholder (TODO 0.44b). */
    val dateUnknown: Boolean = false,
    val taxAdvantaged: Boolean = false
) {
    val gainLoss: Long get() = proceeds - costBasis
}

/** Every short sale, open or not, and every cover, newest first. */
data class ShortTrades(val sales: List<ShortSale> = emptyList(), val covers: List<OtherGain> = emptyList())
