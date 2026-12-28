package com.financeapp.domain.reporting

import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.OtherGainKind
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.ShortSale
import com.financeapp.domain.time.toCalendarDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlin.math.abs

/*
 * Gains that aren't lot sales, for the capital-gains report (TODO 3.7). Where the tax rules for short
 * sales need more than the app knows, the row says so rather than being adjusted.
 */

private const val WASH_WINDOW_DAYS = 30

/** Whether two symbols are the same security: the same symbol, or declared identical in [groups] (TODO 3.6). */
internal class SameSecurity(private val groups: List<List<String>>) {
    private fun key(symbol: String) = symbol.trim().uppercase()
    private fun groupOf(symbol: String) = groups.firstOrNull { group -> group.any { key(it) == key(symbol) } }

    fun matches(a: String, b: String) = key(a) == key(b) || groupOf(a)?.any { key(it) == key(b) } == true

    /** [symbol] for a note, saying when others count as the same. */
    fun named(symbol: String) = if (groupOf(symbol) == null) symbol else "$symbol or a symbol declared identical to it"
}

/** When a short sale was open: from its sale until the last of it was covered, or still ([end] null). */
private class ShortPeriod(val id: Long, val symbol: String, val start: LocalDate, val end: LocalDate?)

private fun shortPeriods(shortSales: List<ShortSale>, gains: List<OtherGain>): List<ShortPeriod> {
    val covers = gains.filter { it.kind == OtherGainKind.COVER }.groupBy { it.sourceId }
    return shortSales.map { short ->
        val lastCover = covers[short.id]?.maxOf { it.gainDate }?.toCalendarDate()
        ShortPeriod(short.id, short.symbol, short.openedDate.toCalendarDate(), lastCover.takeUnless { short.isOpen })
    }
}

/**
 * [gains] as report rows, leaving out those in tax-advantaged accounts. A cover is short-term however
 * long the short was open: what counts is how long the shares delivered were held, and shares bought
 * to cover are delivered at once. For the same reason Form 8949 gives the cover's date as both the
 * date acquired and the date sold (IRS Publication 550 and the Form 8949 instructions).
 */
internal fun otherRealizedGains(
    gains: List<OtherGain>,
    shortSales: List<ShortSale>,
    sales: List<LotSale>,
    heldLots: List<HeldLot>,
    accountNames: Map<Long, String>,
    same: SameSecurity
): List<RealizedGain> = gains.filterNot { it.taxAdvantaged }.map { gain ->
    val isCover = gain.kind == OtherGainKind.COVER
    val start = gain.startDate.toCalendarDate()
    val end = gain.gainDate.toCalendarDate()
    val acquired = if (isCover) end else start
    RealizedGain(
        // The id negated tells the row from a lot sale's, also for setSaleCovered.
        sale = LotSale(
            id = -gain.id, accountId = gain.accountId, symbol = gain.symbol,
            acquiredDate = if (isCover) gain.gainDate else gain.startDate, saleDate = gain.gainDate,
            shares = gain.shares, costBasis = gain.costBasis, proceeds = gain.proceeds,
            covered = gain.covered, noForm1099B = gain.noForm1099B, dateUnknown = gain.dateUnknown
        ),
        accountName = accountNames[gain.accountId].orEmpty(),
        acquired = acquired,
        sold = end,
        term = if (isCover) GainTerm.SHORT else gainTerm(start, end),
        kind = gain.kind,
        shortSold = start.takeIf { isCover },
        notes = if (isCover) coverNotes(gain, start, end, shortSales, sales, heldLots, same) else listOf(RETURN_OF_CAPITAL_NOTE)
    )
}

internal const val RETURN_OF_CAPITAL_NOTE =
    "Return of capital above what the shares cost: no shares were sold. It usually isn't on a Form 1099-B; if it is on yours, untick No Form 1099-B."

private fun coverNotes(
    gain: OtherGain, opened: LocalDate, covered: LocalDate, shortSales: List<ShortSale>, sales: List<LotSale>, heldLots: List<HeldLot>,
    same: SameSecurity
): List<String> = buildList {
    val symbol = gain.symbol
    val name = same.named(symbol)
    val isLoss = gain.gainLoss < 0
    val sold = sales.filter { same.matches(it.symbol, symbol) }
    val held = heldLots.any { same.matches(it.symbol, symbol) && (it.dateUnknown || it.acquiredDate.toCalendarDate() <= covered) } ||
        sold.any { (it.dateUnknown || it.acquiredDate.toCalendarDate() <= covered) && it.saleDate.toCalendarDate() >= opened }
    if (held) {
        add(
            "$name was also held while this short sale was open, and the tax rules for that aren't applied: " +
                (if (isLoss) "this loss may be long-term, " else "the gain may have to be reported for the day of the short sale, ") +
                "and the holding period of the shares held may start again. See Short Sales in IRS Publication 550."
        )
    }
    if (isLoss) {
        fun near(date: Long) = abs(date.toCalendarDate().daysUntil(covered)) <= WASH_WINDOW_DAYS
        if (sold.any { near(it.saleDate) } ||
            shortSales.any { it.id != gain.sourceId && same.matches(it.symbol, symbol) && near(it.openedDate) }
        ) {
            add("Possible wash sale: $name was sold or sold short again within 30 days of this cover. The loss is shown in full.")
        }
        if (covered.monthNumber == 12 && covered.day >= 28) {
            add("A loss on a short sale covered in the last days of the year may belong to the next year, when the trade settled.")
        }
    }
}

/** Notes for the row of a lot sale that a short sale of the same symbol may change; empty for most. */
internal fun shortSaleNotes(row: RealizedGain, shortSales: List<ShortSale>, gains: List<OtherGain>, same: SameSecurity): List<String> {
    val symbol = row.sale.symbol
    val name = same.named(symbol)
    if (shortSales.none { same.matches(it.symbol, symbol) }) return emptyList()
    return buildList {
        if (row.term == GainTerm.LONG) {
            val restarted = shortPeriods(shortSales, gains).any {
                same.matches(it.symbol, symbol) && it.start <= row.sold && (it.end == null || it.end >= row.purchased) &&
                    gainTerm(row.acquired, it.start) == GainTerm.SHORT
            }
            if (restarted) {
                add(
                    "$name was sold short before these shares had been held for more than a year, so their holding period may have " +
                        "started again and this may be short-term. See Short Sales in IRS Publication 550."
                )
            }
        }
        val bought = gains.any {
            it.kind == OtherGainKind.COVER && same.matches(it.symbol, symbol) &&
                abs(it.gainDate.toCalendarDate().daysUntil(row.sold)) <= WASH_WINDOW_DAYS
        }
        if (row.proceeds < row.costBasis && bought) {
            add("Possible wash sale: $name was bought to cover a short sale within 30 days of this loss. Nothing is disallowed for it here.")
        }
    }
}
