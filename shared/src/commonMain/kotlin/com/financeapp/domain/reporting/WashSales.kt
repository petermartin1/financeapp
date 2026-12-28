package com.financeapp.domain.reporting

import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.WashSaleReplacement
import com.financeapp.domain.time.toCalendarDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.math.min
import kotlin.math.roundToLong

/** Days either side of a loss sale in which buying the same security makes it a wash sale. */
const val WASH_SALE_WINDOW_DAYS = 30

/** Share counts are doubles; differences smaller than this are rounding noise. */
private const val SHARE_EPSILON = 1e-9

/**
 * "Substantially identical" is taken to mean the same symbol, ignoring case and spaces, or one the
 * user declared identical to it ([LotSale.identicalSymbols]).
 */
private fun symbolKey(symbol: String): String = symbol.trim().uppercase()

/** The shares sold, in today's shares: a sale from before a split counts as that many more (or fewer). */
private val LotSale.sharesToday: Double get() = shares * splitFactor

/** The purchase a sale row's shares came from: its lot, or the row itself when it has no lot link. */
private fun purchaseKey(sale: LotSale): Long = sale.lotId ?: -sale.id

/**
 * A disallowed loss attached to some of a purchase's shares until they are sold. [startUnknown]: the
 * holding period was carried over from shares whose purchase date is unknown (TODO 0.44b).
 * [permanent]: the shares are in a tax-advantaged account, so the loss is lost for good and only
 * marks them as used up as a replacement; it carries no adjustment or holding period (TODO 3.6).
 */
private class Tranche(
    var shares: Double,
    var adjustment: Long,
    val holdingStart: LocalDate,
    val startUnknown: Boolean,
    val permanent: Boolean = false
)

/** One purchase lot: the shares still held plus every share sold from it. */
private class Purchase(
    val key: Long,
    val accountId: Long,
    val symbol: String,
    val acquired: LocalDate,
    val shares: Double,
    /** Its sales as (date, shares), for "how many were sold by then". */
    val sales: List<Pair<LocalDate, Double>>,
    /** True when built from a sale row with no lot link (recorded before TODO 3.5). */
    val legacy: Boolean,
    /** Its purchase date is a placeholder (TODO 0.44b): never a wash-sale replacement. */
    val dateUnknown: Boolean,
    /** Bought in a tax-advantaged account (IRA/401k, TODO 3.6). */
    val taxAdvantaged: Boolean
) {
    val tranches = ArrayDeque<Tranche>()
    var processedSold = 0.0

    fun soldOnOrBefore(date: LocalDate): Double = sales.filter { it.first <= date }.sumOf { it.second }

    /** Shares not sold by [date] and not already carrying another wash sale's loss. */
    fun freeOn(date: LocalDate): Double {
        val sold = soldOnOrBefore(date)
        // Sales on [date] not yet processed will use designated shares first.
        val pendingSales = (sold - processedSold).coerceAtLeast(0.0)
        val designated = (tranches.sumOf { it.shares } - pendingSales).coerceAtLeast(0.0)
        return shares - sold - designated
    }
}

/** Splits [total] cents in proportion to [weights], to the cent, the parts adding up exactly. */
private fun splitCents(total: Long, weights: List<Double>): List<Long> {
    val sum = weights.sum()
    if (weights.size <= 1 || sum <= 0.0) return listOf(total) + List((weights.size - 1).coerceAtLeast(0)) { 0L }
    var cumulative = 0.0
    var allotted = 0L
    return weights.mapIndexed { i, w ->
        cumulative += w
        val upTo = if (i == weights.lastIndex) total else (total * (cumulative / sum)).roundToLong()
        (upTo - allotted).also { allotted = upTo }
    }
}

/**
 * Every recorded sale as report rows with wash sales applied (TODO 3.6), oldest first.
 *
 * Sales are worked through in date order. A sale at a loss is a wash sale to the extent the same
 * symbol was bought, in any account, within [WASH_SALE_WINDOW_DAYS] days before or after it
 * (IRC section 1091): the loss on as many shares as were bought back is disallowed (code W) and added to
 * the basis of the replacement shares, whose holding period then includes the sold shares'. The
 * replacement shares are taken in the order they were bought, each share absorbing one loss.
 *
 * Shares bought back in a tax-advantaged account (IRA/401k) still make the loss a wash sale, but the
 * loss is lost for good (Rev. Rul. 2008-5): the replacement is marked [WashSaleReplacement.permanent]
 * and nothing is added to those shares' basis or holding period. Sales in a tax-advantaged account
 * aren't taxable: they give no rows and never make a wash sale (TODO 3.6).
 *
 * Not replacements: the unsold rest of the same purchase lot (Rev. Rul. 56-602), shares sold
 * on or before the loss sale's date (including other lots sold in the same sale), and lots whose
 * purchase date is unknown (TODO 0.44b), since their placeholder date says nothing about when they
 * were bought. Rows whose holding period starts at an unknown date are marked [RealizedGain.dateUnknown]. When replacement
 * shares are sold their adjustment comes with them; a sale that draws on both adjusted and plain
 * shares of a lot becomes one row for each.
 *
 * Symbols the user declared substantially identical ([LotSale.identicalSymbols]) count as the same
 * symbol, matched share for share as the shares stood on the sale date.
 *
 * Matching is done in today's shares, since a split changes the held lots but not the recorded sales
 * ([LotSale.splitFactor]). Rows and their replacements are given in the shares of the sale.
 *
 * [heldLots] are the lots still held; together with the lots named by [sales] they are every
 * purchase. Sales with no lot link (recorded before TODO 3.5) are each their own purchase.
 */
fun realizedGainsWithWashSales(
    sales: List<LotSale>,
    heldLots: List<HeldLot>,
    accountNames: Map<Long, String>
): List<RealizedGain> = replayWashSales(sales, heldLots, accountNames).first

/**
 * The wash-sale adjustment still on a held lot's shares (TODO 3.6): the disallowed losses added to
 * the basis of [shares] of its shares, and where their holding period starts.
 */
data class HeldLotWashAdjustment(
    /** How many of the lot's shares carry an adjustment. */
    val shares: Double,
    /** The disallowed loss added to those shares' basis, in cents. */
    val adjustment: Long,
    /** The earliest holding-period start among the adjusted shares (carried over from the sold ones). */
    val holdingStart: LocalDate
)

/**
 * For each lot in [heldLots] that still carries a wash-sale adjustment, that adjustment, keyed by
 * lot id. It is what [realizedGainsWithWashSales] would add to the basis if those shares were sold
 * now, so the holding screens agree with the capital-gains report. Lots with none are left out.
 */
fun heldLotWashAdjustments(sales: List<LotSale>, heldLots: List<HeldLot>): Map<Long, HeldLotWashAdjustment> {
    val purchases = replayWashSales(sales, heldLots, emptyMap()).second
    return heldLots.mapNotNull { lot ->
        val tranches = purchases[lot.lotId]?.tranches.orEmpty()
            .filter { !it.permanent && it.shares > SHARE_EPSILON && it.adjustment != 0L }
        if (tranches.isEmpty()) null
        else lot.lotId to HeldLotWashAdjustment(
            shares = tranches.sumOf { it.shares },
            adjustment = tranches.sumOf { it.adjustment },
            holdingStart = tranches.minOf { it.holdingStart }
        )
    }.toMap()
}

/** The wash-sale adjustment carried by each holding's lots, summed per [HeldLot.holdingId]; holdings with none are left out. */
fun holdingWashAdjustments(sales: List<LotSale>, heldLots: List<HeldLot>): Map<Long, Long> {
    val holdingOf = heldLots.associate { it.lotId to it.holdingId }
    return heldLotWashAdjustments(sales, heldLots).entries
        .groupBy({ holdingOf.getValue(it.key) }, { it.value.adjustment })
        .mapValues { it.value.sum() }
        .filterValues { it != 0L }
}

private fun replayWashSales(
    sales: List<LotSale>,
    heldLots: List<HeldLot>,
    accountNames: Map<Long, String>
): Pair<List<RealizedGain>, Map<Long, Purchase>> {
    val purchases = buildPurchases(sales, heldLots)
    val bySymbol = purchases.values.groupBy { it.symbol }
    val rows = mutableListOf<RealizedGain>()

    for (sale in sales.sortedWith(compareBy({ it.saleDate }, { it.id }))) {
        val sold = sale.saleDate.toCalendarDate()
        val bought = sale.acquiredDate.toCalendarDate()
        val purchase = purchases.getValue(purchaseKey(sale))

        // Adjusted shares (oldest adjustment first), then the plain rest.
        data class Part(val shares: Double, val adjustment: Long, val holdingStart: LocalDate, val startUnknown: Boolean)
        val parts = mutableListOf<Part>()
        var left = sale.sharesToday
        while (left > SHARE_EPSILON && purchase.tranches.isNotEmpty()) {
            val tranche = purchase.tranches.first()
            val whole = tranche.shares <= left + SHARE_EPSILON
            val take = if (whole) tranche.shares else left
            val adjustment = if (whole) tranche.adjustment else (tranche.adjustment * (take / tranche.shares)).roundToLong()
            parts += Part(take, adjustment, tranche.holdingStart, tranche.startUnknown || sale.dateUnknown)
            if (whole) {
                purchase.tranches.removeFirst()
            } else {
                tranche.shares -= take
                tranche.adjustment -= adjustment
            }
            left -= take
        }
        if (left > SHARE_EPSILON || parts.isEmpty()) parts += Part(left.coerceAtLeast(0.0), 0, bought, sale.dateUnknown)
        purchase.processedSold += sale.sharesToday
        // Not taxable: no gain or loss to report and no loss to disallow (TODO 3.6).
        if (sale.taxAdvantaged) continue

        val weights = parts.map { it.shares }
        val proceeds = splitCents(sale.proceeds, weights)
        val costs = splitCents(sale.costBasis, weights)

        parts.forEachIndexed { i, part ->
            val basis = costs[i] + part.adjustment
            val loss = basis - proceeds[i]
            val replacements = if (loss > 0) {
                washReplacements(sale, purchase, part.shares, loss, sold, part.holdingStart, part.startUnknown, purchasesOfSameSecurity(sale, purchase, bySymbol))
            } else {
                emptyList()
            }
            rows += RealizedGain(
                sale = sale,
                accountName = accountNames[sale.accountId].orEmpty(),
                acquired = part.holdingStart,
                sold = sold,
                term = gainTerm(part.holdingStart, sold),
                shares = part.shares / sale.splitFactor,
                proceeds = proceeds[i],
                costBasis = basis,
                purchased = bought,
                basisAdjustment = part.adjustment,
                washSaleDisallowed = replacements.sumOf { it.disallowed },
                washReplacements = replacements,
                piece = i,
                dateUnknown = part.startUnknown
            )
        }
    }
    return rows to purchases
}

/** The purchases of the symbol [sale] drew on ([own]) and of those the user declared substantially identical to it (TODO 3.6). */
private fun purchasesOfSameSecurity(sale: LotSale, own: Purchase, bySymbol: Map<String, List<Purchase>>): List<Purchase> =
    (listOf(own.symbol) + sale.identicalSymbols.keys.map(::symbolKey)).distinct().flatMap { bySymbol[it].orEmpty() }

/**
 * Matches a loss of [loss] cents on [shares] shares sold on [sold] against purchases of the same
 * security within the window, earliest bought first, and puts each one's part of the disallowed loss
 * on its shares.
 */
private fun washReplacements(
    sale: LotSale,
    own: Purchase,
    shares: Double,
    loss: Long,
    sold: LocalDate,
    holdingStart: LocalDate,
    startUnknown: Boolean,
    sameSecurity: List<Purchase>
): List<WashSaleReplacement> {
    if (shares <= SHARE_EPSILON) return emptyList()
    val from = sold.minus(WASH_SALE_WINDOW_DAYS, DateTimeUnit.DAY)
    val to = sold.plus(WASH_SALE_WINDOW_DAYS, DateTimeUnit.DAY)
    // Today's shares of a declared-identical symbol per today's share of the sold one: both may have split since.
    val identicalFactors = sale.identicalSymbols.mapKeys { symbolKey(it.key) }
    fun perSoldShare(candidate: Purchase): Double =
        if (candidate.symbol == own.symbol) 1.0 else identicalFactors.getValue(candidate.symbol) / sale.splitFactor
    val candidates = sameSecurity
        .filter { it !== own && it.acquired in from..to }
        // A placeholder date says nothing about when the shares were bought (TODO 0.44b).
        .filterNot { it.dateUnknown }
        // A sale with no lot link can't tell its lot's unsold rest from another purchase: a lot in
        // the same account bought the same day is taken to be that rest.
        .filterNot { own.legacy && it.symbol == own.symbol && it.accountId == sale.accountId && it.acquired == own.acquired }
        .sortedWith(compareBy({ it.acquired }, { it.key }))
    // Never negative: an unknown purchase date can be a placeholder later than the sale.
    val heldDays = holdingStart.daysUntil(sold).coerceAtLeast(0)
    val replacements = mutableListOf<WashSaleReplacement>()
    var matched = 0.0
    var disallowedSoFar = 0L
    for (candidate in candidates) {
        val ratio = perSoldShare(candidate)
        val free = candidate.freeOn(sold) / ratio
        if (free <= SHARE_EPSILON) continue
        val take = min(free, shares - matched)
        matched += take
        val complete = matched >= shares - SHARE_EPSILON
        val disallowed = if (complete) loss else (loss * (matched / shares)).roundToLong()
        val part = disallowed - disallowedSoFar
        disallowedSoFar = disallowed
        if (candidate.taxAdvantaged) {
            // Lost for good: the shares are only marked as used up as a replacement (TODO 3.6).
            candidate.tranches.addLast(Tranche(take * ratio, 0, candidate.acquired, startUnknown = false, permanent = true))
        } else {
            candidate.tranches.addLast(Tranche(take * ratio, part, candidate.acquired.minus(heldDays, DateTimeUnit.DAY), startUnknown))
        }
        replacements += WashSaleReplacement(
            candidate.accountId, candidate.acquired, take / sale.splitFactor, part, permanent = candidate.taxAdvantaged,
            symbol = candidate.symbol.takeIf { it != own.symbol }
        )
        if (complete) break
    }
    return replacements
}

private fun buildPurchases(sales: List<LotSale>, heldLots: List<HeldLot>): Map<Long, Purchase> {
    val salesByKey = sales.groupBy { purchaseKey(it) }
    val heldById = heldLots.associateBy { it.lotId }
    return (salesByKey.keys + heldById.keys).associateWith { key ->
        val held = heldById[key]
        val sold = salesByKey[key].orEmpty()
        val first = sold.firstOrNull()
        Purchase(
            key = key,
            accountId = held?.accountId ?: first!!.accountId,
            symbol = symbolKey(held?.symbol ?: first!!.symbol),
            acquired = (held?.acquiredDate ?: first!!.acquiredDate).toCalendarDate(),
            shares = (held?.shares ?: 0.0) + sold.sumOf { it.sharesToday },
            sales = sold.map { it.saleDate.toCalendarDate() to it.sharesToday },
            legacy = key < 0,
            // A held lot's own flag is current; a used-up one's comes from its sales.
            dateUnknown = held?.dateUnknown ?: sold.any { it.dateUnknown },
            taxAdvantaged = held?.taxAdvantaged ?: first!!.taxAdvantaged
        )
    }
}
