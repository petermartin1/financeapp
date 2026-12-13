package com.financeapp.domain.investments

import com.financeapp.domain.model.AssetAllocation
import kotlin.math.abs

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

data class RebalancePlan(
    val rows: List<RebalanceRow> = emptyList(),
    val targetTotalBasisPoints: Int = 0,
    /** Uninvested cash in the investment accounts, counted in the portfolio (TODO 3.8). */
    val cashCents: Long = 0,
    /** Trades smaller than this are held; 0 means no minimum (TODO 3.8). */
    val minTradeCents: Long = 0
) {
    val hasTargets: Boolean get() = rows.any { it.targetBasisPoints != null }
    /** True when the targets total 100% and there is something to value, so trades are suggested. */
    val isComplete: Boolean get() = rows.isNotEmpty() && rows.all { it.tradeCents != null }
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
