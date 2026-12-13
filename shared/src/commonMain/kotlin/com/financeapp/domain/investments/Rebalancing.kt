package com.financeapp.domain.investments

import com.financeapp.domain.model.AssetAllocation
import java.math.BigInteger
import kotlin.math.abs

/** What kind of asset a symbol is, for targets by asset class (TODO 3.8). */
enum class AssetClass(val label: String) {
    STOCKS("Stocks"), BONDS("Bonds"), CASH("Cash"), OTHER("Other");

    companion object {
        /** A symbol nobody has classified counts as stocks. */
        val DEFAULT = STOCKS

        /** The class stored under [name], or null for a value this version doesn't know. */
        fun fromStored(name: String): AssetClass? = entries.firstOrNull { it.name == name }
    }
}

/** Whether targets are set per symbol (TODO 3.4) or per asset class (TODO 3.8). */
enum class TargetMode {
    SYMBOL, ASSET_CLASS;

    companion object {
        /** The stored mode; anything unknown (or nothing stored) falls back to per symbol. */
        fun fromStored(name: String?): TargetMode = entries.firstOrNull { it.name == name } ?: SYMBOL
    }
}

/**
 * One symbol's position against its target (TODO 3.4), or the investment accounts' uninvested cash
 * when [isCash] (TODO 3.8). Percentages are of the priced portfolio plus that cash.
 * [targetValueCents] and [tradeCents] are null unless the targets total exactly 100%; a positive
 * trade is a buy, a negative one a sale, 0 means on target. For the cash row a trade is the change
 * in cash (negative = cash to invest, positive = cash the sales raise).
 */
data class RebalanceRow(
    val symbol: String,
    val name: String?,
    val marketValueCents: Long,
    val currentPercent: Double,
    /** The stored target in basis points (60% = 6000), or null when none is set. */
    val targetBasisPoints: Int?,
    val targetValueCents: Long?,
    /** What reaching the target exactly takes, before the minimum trade is applied. */
    val tradeCents: Long?,
    /** Current minus target percentage (positive = overweight), or null with no target set anywhere. */
    val driftPercent: Double?,
    val isCash: Boolean = false,
    /** The trade is non-zero but smaller than the minimum trade, so it is held instead (TODO 3.8). */
    val belowMinimum: Boolean = false,
    /**
     * The trade to make: [tradeCents], or 0 when [belowMinimum]. For the cash row, the change in cash
     * after the suggested trades are made. Null when [tradeCents] is.
     */
    val suggestedTradeCents: Long? = tradeCents
)

/**
 * One asset class against its target (TODO 3.8). [members] are the class's symbols (largest first)
 * and, for [AssetClass.CASH], the uninvested cash row last; their trades add up to [tradeCents]
 * except for [unplacedCents]. Percentages, nullability and signs are as for [RebalanceRow].
 */
data class AssetClassRow(
    val assetClass: AssetClass,
    val marketValueCents: Long,
    val currentPercent: Double,
    val targetBasisPoints: Int?,
    val targetValueCents: Long?,
    val tradeCents: Long?,
    val driftPercent: Double?,
    val members: List<RebalanceRow>,
    /**
     * The part of a buy with no holding in the class to put it in (the class holds nothing yet).
     * Until one is added that money stays in cash, so the cash row shows it.
     */
    val unplacedCents: Long = 0,
    /** The members' suggested trades added up (after the minimum trade), plus [unplacedCents]. */
    val suggestedTradeCents: Long? = tradeCents
)

data class RebalancePlan(
    /** One row per symbol (and the cash row); in asset-class mode, every class's members in class order. */
    val rows: List<RebalanceRow> = emptyList(),
    val targetTotalBasisPoints: Int = 0,
    /** Uninvested cash in the investment accounts, counted in the portfolio (TODO 3.8). */
    val cashCents: Long = 0,
    /** Trades smaller than this are held; 0 means no minimum (TODO 3.8). */
    val minTradeCents: Long = 0,
    val mode: TargetMode = TargetMode.SYMBOL,
    /** Every asset class, in [AssetClass] order, in asset-class mode; empty in symbol mode (TODO 3.8). */
    val classes: List<AssetClassRow> = emptyList()
) {
    val hasTargets: Boolean get() = when (mode) {
        TargetMode.SYMBOL -> rows.any { it.targetBasisPoints != null }
        TargetMode.ASSET_CLASS -> classes.any { it.targetBasisPoints != null }
    }

    /** True when the targets total 100% and there is something to value, so trades are suggested. */
    val isComplete: Boolean get() = rows.isNotEmpty() && rows.all { it.tradeCents != null } &&
        classes.all { it.tradeCents != null }
}

object Rebalancing {
    const val FULL_BASIS_POINTS = 10_000

    /**
     * The target key for uninvested cash. Stored alongside the per-symbol targets; the leading "$"
     * keeps it apart from any ticker.
     */
    const val CASH_KEY = "\$CASH"

    /**
     * Builds the plan from the priced [allocation] (one entry per holding; a symbol held in several
     * accounts is combined), the [targets] per symbol in basis points (the cash target under
     * [CASH_KEY]) and the investment accounts' uninvested [cashCents]. Once any target is set, a
     * held symbol without one counts as 0% (sell it all) and a targeted symbol not held counts as
     * $0 held (buy it); cash without a target counts as 0% too (invest it all). Target values are
     * rounded to the cent by largest remainder so they add up to the portfolio value exactly and
     * the trades net to zero. A non-zero trade smaller than [minTradeCents] is held; the cash row's
     * suggested change then follows only the trades actually made.
     */
    fun plan(
        allocation: List<AssetAllocation>,
        targets: Map<String, Int>,
        cashCents: Long = 0,
        minTradeCents: Long = 0
    ): RebalancePlan {
        val held = allocation.groupBy { it.symbol }.mapValues { (_, items) ->
            items.sumOf { it.marketValue } to items.firstNotNullOfOrNull { it.name }
        }
        val includeCash = cashCents != 0L || CASH_KEY in targets
        val total = held.values.sumOf { it.first } + if (includeCash) cashCents else 0L
        val targetTotal = targets.values.sum()
        val anyTarget = targets.isNotEmpty()
        val symbols = (held.keys + targets.keys - CASH_KEY)
            .sortedWith(compareByDescending<String> { held[it]?.first ?: 0L }.thenBy { it }) +
            listOfNotNull(CASH_KEY.takeIf { includeCash })
        val targetValues = if (targetTotal == FULL_BASIS_POINTS && total > 0) {
            apportion(total, symbols.map { targets[it] ?: 0 })
        } else null

        val rows = symbols.mapIndexed { i, symbol ->
            val isCash = symbol == CASH_KEY
            val value = if (isCash) cashCents else held[symbol]?.first ?: 0L
            val percent = if (total > 0) value.toDouble() / total * 100 else 0.0
            val target = targets[symbol]
            val trade = targetValues?.get(i)?.minus(value)
            val belowMinimum = !isCash && trade != null && trade != 0L && abs(trade) < minTradeCents
            RebalanceRow(
                symbol = symbol,
                name = if (isCash) "Cash" else held[symbol]?.second,
                marketValueCents = value,
                currentPercent = percent,
                targetBasisPoints = target,
                targetValueCents = targetValues?.get(i),
                tradeCents = trade,
                driftPercent = if (anyTarget) percent - (target ?: 0) / 100.0 else null,
                isCash = isCash,
                belowMinimum = belowMinimum,
                suggestedTradeCents = if (belowMinimum) 0L else trade
            )
        }
        val netBought = rows.filter { !it.isCash }.sumOf { it.suggestedTradeCents ?: 0L }
        val withCash = rows.map { row ->
            if (row.isCash && row.tradeCents != null) row.copy(suggestedTradeCents = -netBought) else row
        }
        return RebalancePlan(withCash, targetTotal, if (includeCash) cashCents else 0L, minTradeCents)
    }

    /**
     * Builds the plan from targets per asset class (TODO 3.8). Each symbol's class comes from
     * [assetClasses] (default [AssetClass.DEFAULT]); the investment accounts' uninvested [cashCents]
     * belong to [AssetClass.CASH]. A class without a target counts as 0% once any class has one.
     * Class target values are rounded to the cent by largest remainder, as in [plan].
     *
     * The rule for a class's trade: it is split across the class's members in proportion to their
     * current value (largest remainder, so the parts add up to the cent). When the class holds
     * nothing of value, a Cash-class trade goes to uninvested cash and any other class's is split
     * evenly across its symbols; a class with no symbols at all leaves the trade unplaced (see
     * [AssetClassRow.unplacedCents]). The minimum trade applies to each symbol's trade; the cash
     * row's suggested change, as in [plan], follows only the trades actually made.
     */
    fun planByClass(
        allocation: List<AssetAllocation>,
        classTargets: Map<AssetClass, Int>,
        assetClasses: Map<String, AssetClass>,
        cashCents: Long = 0,
        minTradeCents: Long = 0
    ): RebalancePlan {
        val held = allocation.groupBy { it.symbol }.mapValues { (_, items) ->
            items.sumOf { it.marketValue } to items.firstNotNullOfOrNull { it.name }
        }
        val total = held.values.sumOf { it.first } + cashCents
        val includeCash = cashCents != 0L || total > 0
        val targetTotal = classTargets.values.sum()
        val anyTarget = classTargets.isNotEmpty()
        val classes = AssetClass.entries
        val classTargetValues = if (targetTotal == FULL_BASIS_POINTS && total > 0) {
            apportion(total, classes.map { classTargets[it] ?: 0 })
        } else null
        val bySize = held.keys.sortedWith(compareByDescending<String> { held.getValue(it).first }.thenBy { it })
        val symbolsByClass = bySize.groupBy { assetClasses[it] ?: AssetClass.DEFAULT }
        fun percentOf(value: Long) = if (total > 0) value.toDouble() / total * 100 else 0.0

        // First the classes and their symbols' trades; the cash row follows from those.
        class Draft(val row: AssetClassRow, val symbolRows: List<RebalanceRow>, val hasCash: Boolean)
        val drafts = classes.mapIndexed { i, assetClass ->
            val symbols = symbolsByClass[assetClass].orEmpty()
            val hasCash = assetClass == AssetClass.CASH && includeCash
            val values = symbols.map { held.getValue(it).first } + listOfNotNull(cashCents.takeIf { hasCash })
            val value = values.sum()
            val target = classTargets[assetClass]
            val trade = classTargetValues?.get(i)?.minus(value)
            val split = trade?.let { distribute(it, values, cashIndex = if (hasCash) values.lastIndex else null) }
            val symbolRows = symbols.mapIndexed { j, symbol ->
                val symbolValue = held.getValue(symbol).first
                val share = split?.first?.get(j)
                val belowMinimum = share != null && share != 0L && abs(share) < minTradeCents
                RebalanceRow(
                    symbol = symbol,
                    name = held.getValue(symbol).second,
                    marketValueCents = symbolValue,
                    currentPercent = percentOf(symbolValue),
                    targetBasisPoints = null,
                    targetValueCents = share?.let { symbolValue + it },
                    tradeCents = share,
                    driftPercent = null,
                    belowMinimum = belowMinimum,
                    suggestedTradeCents = if (belowMinimum) 0L else share
                )
            }
            val percent = percentOf(value)
            Draft(
                AssetClassRow(
                    assetClass = assetClass,
                    marketValueCents = value,
                    currentPercent = percent,
                    targetBasisPoints = target,
                    targetValueCents = classTargetValues?.get(i),
                    tradeCents = trade,
                    driftPercent = if (anyTarget) percent - (target ?: 0) / 100.0 else null,
                    members = emptyList(),
                    unplacedCents = split?.second ?: 0L
                ),
                symbolRows,
                hasCash
            )
        }

        val allSymbolRows = drafts.flatMap { it.symbolRows }
        val complete = classTargetValues != null
        val cashRow = if (includeCash) {
            // The cash row takes what the symbol trades leave: its own share of the Cash class's
            // trade plus anything unplaced, so all trades net to zero.
            val trade = if (complete) -allSymbolRows.sumOf { it.tradeCents ?: 0L } else null
            RebalanceRow(
                symbol = CASH_KEY,
                name = "Cash",
                marketValueCents = cashCents,
                currentPercent = percentOf(cashCents),
                targetBasisPoints = null,
                targetValueCents = trade?.let { cashCents + it },
                tradeCents = trade,
                driftPercent = null,
                isCash = true,
                suggestedTradeCents = if (complete) -allSymbolRows.sumOf { it.suggestedTradeCents ?: 0L } else null
            )
        } else null

        val classRows = drafts.map { draft ->
            val members = draft.symbolRows + listOfNotNull(cashRow.takeIf { draft.hasCash })
            val suggested = draft.row.tradeCents?.let {
                members.sumOf { m -> m.suggestedTradeCents ?: 0L } + draft.row.unplacedCents
            }
            draft.row.copy(members = members, suggestedTradeCents = suggested)
        }
        return RebalancePlan(
            rows = classRows.flatMap { it.members },
            targetTotalBasisPoints = targetTotal,
            cashCents = if (includeCash) cashCents else 0L,
            minTradeCents = minTradeCents,
            mode = TargetMode.ASSET_CLASS,
            classes = classRows
        )
    }

    /**
     * Splits a class's [trade] across members worth [values], returning each member's part and
     * the part with nowhere to go. See [planByClass] for the rule. Exact: the parts plus the
     * unplaced amount always equal [trade].
     */
    private fun distribute(trade: Long, values: List<Long>, cashIndex: Int?): Pair<List<Long>, Long> {
        if (values.isEmpty()) return emptyList<Long>() to trade
        if (trade == 0L) return values.map { 0L } to 0L
        val positive = values.map { maxOf(it, 0L) }
        val weights = when {
            positive.any { it > 0 } -> positive
            cashIndex != null -> values.indices.map { if (it == cashIndex) 1L else 0L }
            else -> values.map { 1L }
        }
        val magnitude = BigInteger.valueOf(abs(trade))
        val weightTotal = weights.fold(BigInteger.ZERO) { acc, w -> acc + BigInteger.valueOf(w) }
        val exact = weights.map { magnitude * BigInteger.valueOf(it) }
        val parts = exact.map { (it / weightTotal).toLong() }.toMutableList()
        var leftover = abs(trade) - parts.sum()
        val byRemainder = exact.indices.sortedByDescending { exact[it] % weightTotal }
        for (i in byRemainder) {
            if (leftover <= 0) break
            parts[i] += 1
            leftover--
        }
        val sign = if (trade < 0) -1L else 1L
        return parts.map { it * sign } to 0L
    }

    /** Splits [total] cents by [basisPoints] (which sum to 100%) so the parts add up to [total]. */
    private fun apportion(total: Long, basisPoints: List<Int>): List<Long> {
        val exact = basisPoints.map { total * it }
        val parts = exact.map { it / FULL_BASIS_POINTS }.toMutableList()
        var leftover = total - parts.sum()
        val byRemainder = exact.indices.sortedByDescending { exact[it] % FULL_BASIS_POINTS }
        for (i in byRemainder) {
            if (leftover <= 0) break
            parts[i] += 1
            leftover--
        }
        return parts
    }
}
