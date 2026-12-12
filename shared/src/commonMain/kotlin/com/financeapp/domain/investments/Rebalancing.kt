package com.financeapp.domain.investments

import com.financeapp.domain.model.AssetAllocation

/**
 * One symbol's position against its target (TODO 3.4). Percentages are of the priced portfolio.
 * [targetValueCents] and [tradeCents] are null unless the targets total exactly 100%; a positive
 * trade is a buy, a negative one a sale, 0 means on target.
 */
data class RebalanceRow(
    val symbol: String,
    val name: String?,
    val marketValueCents: Long,
    val currentPercent: Double,
    /** The stored target in basis points (60% = 6000), or null when none is set. */
    val targetBasisPoints: Int?,
    val targetValueCents: Long?,
    val tradeCents: Long?,
    /** Current minus target percentage (positive = overweight), or null with no target set anywhere. */
    val driftPercent: Double?
)

data class RebalancePlan(
    val rows: List<RebalanceRow> = emptyList(),
    val targetTotalBasisPoints: Int = 0
) {
    val hasTargets: Boolean get() = rows.any { it.targetBasisPoints != null }
    /** True when the targets total 100% and there is something to value, so trades are suggested. */
    val isComplete: Boolean get() = rows.isNotEmpty() && rows.all { it.tradeCents != null }
}

object Rebalancing {
    const val FULL_BASIS_POINTS = 10_000

    /**
     * Builds the plan from the priced [allocation] (one entry per holding; a symbol held in several
     * accounts is combined) and the [targets] per symbol in basis points. Once any target is set, a
     * held symbol without one counts as 0% (sell it all) and a targeted symbol not held counts as
     * $0 held (buy it). Target values are rounded to the cent by largest remainder so they add up to
     * the portfolio value exactly and the trades net to zero.
     */
    fun plan(allocation: List<AssetAllocation>, targets: Map<String, Int>): RebalancePlan {
        val held = allocation.groupBy { it.symbol }.mapValues { (_, items) ->
            items.sumOf { it.marketValue } to items.firstNotNullOfOrNull { it.name }
        }
        val total = held.values.sumOf { it.first }
        val targetTotal = targets.values.sum()
        val anyTarget = targets.isNotEmpty()
        val symbols = (held.keys + targets.keys)
            .sortedWith(compareByDescending<String> { held[it]?.first ?: 0L }.thenBy { it })
        val targetValues = if (targetTotal == FULL_BASIS_POINTS && total > 0) {
            apportion(total, symbols.map { targets[it] ?: 0 })
        } else null

        val rows = symbols.mapIndexed { i, symbol ->
            val value = held[symbol]?.first ?: 0L
            val percent = if (total > 0) value.toDouble() / total * 100 else 0.0
            val target = targets[symbol]
            RebalanceRow(
                symbol = symbol,
                name = held[symbol]?.second,
                marketValueCents = value,
                currentPercent = percent,
                targetBasisPoints = target,
                targetValueCents = targetValues?.get(i),
                tradeCents = targetValues?.get(i)?.minus(value),
                driftPercent = if (anyTarget) percent - (target ?: 0) / 100.0 else null
            )
        }
        return RebalancePlan(rows, targetTotal)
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
