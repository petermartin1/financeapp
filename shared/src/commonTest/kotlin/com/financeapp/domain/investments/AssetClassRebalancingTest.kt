package com.financeapp.domain.investments

import com.financeapp.domain.model.AssetAllocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rebalancing by asset class instead of by symbol (TODO 3.8). */
class AssetClassRebalancingTest {
    private fun alloc(symbol: String, value: Long) = AssetAllocation(symbol, null, value, 0.0)

    private fun RebalancePlan.cls(assetClass: AssetClass) = classes.single { it.assetClass == assetClass }
    private fun RebalancePlan.row(symbol: String) = rows.single { it.symbol == symbol }
    private val RebalancePlan.cashRow get() = rows.single { it.isCash }

    @Test
    fun `class targets give class trades split across each class's holdings by current value`() {
        // $5,000: Stocks $4,000 (VTI 3,000 + VXUS 1,000), Bonds $1,000. Target 60/40.
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 3_000_00L), alloc("VXUS", 1_000_00L), alloc("BND", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 6_000, AssetClass.BONDS to 4_000),
            assetClasses = mapOf("BND" to AssetClass.BONDS)
        )

        assertEquals(TargetMode.ASSET_CLASS, plan.mode)
        assertTrue(plan.hasTargets)
        assertTrue(plan.isComplete)
        assertEquals(10_000, plan.targetTotalBasisPoints)
        assertEquals(AssetClass.entries.toList(), plan.classes.map { it.assetClass })
        val stocks = plan.cls(AssetClass.STOCKS)
        assertEquals(4_000_00L, stocks.marketValueCents)
        assertEquals(80.0, stocks.currentPercent, 1e-9)
        assertEquals(20.0, stocks.driftPercent!!, 1e-9)
        assertEquals(3_000_00L, stocks.targetValueCents)
        assertEquals(-1_000_00L, stocks.tradeCents)
        assertEquals(listOf("VTI", "VXUS"), stocks.members.map { it.symbol })
        assertEquals(listOf(-750_00L, -250_00L), stocks.members.map { it.tradeCents })
        assertEquals(listOf(2_250_00L, 750_00L), stocks.members.map { it.targetValueCents })
        assertEquals(1_000_00L, plan.cls(AssetClass.BONDS).tradeCents)
        assertEquals(1_000_00L, plan.row("BND").tradeCents)
        assertEquals(-20.0, plan.cls(AssetClass.BONDS).driftPercent!!, 1e-9)
        // No class target counts as 0%; nothing is held there, so nothing moves.
        assertEquals(0L, plan.cls(AssetClass.OTHER).tradeCents)
        assertEquals(0.0, plan.cls(AssetClass.OTHER).driftPercent!!, 1e-9)
        // The symbol rows carry no per-symbol target or drift in this mode.
        assertTrue(plan.rows.all { it.targetBasisPoints == null && it.driftPercent == null })
        // Every class's symbols are in rows, and the trades net to zero.
        assertEquals(0L, plan.rows.sumOf { it.tradeCents!! })
        assertEquals(0L, plan.cashRow.tradeCents)
    }

    @Test
    fun `a symbol with no asset class counts as stocks and one assigned elsewhere moves`() {
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 1_000_00L), alloc("GLD", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 10_000),
            assetClasses = mapOf("GLD" to AssetClass.OTHER)
        )

        assertEquals(listOf("VTI"), plan.cls(AssetClass.STOCKS).members.map { it.symbol })
        assertEquals(listOf("GLD"), plan.cls(AssetClass.OTHER).members.map { it.symbol })
        assertEquals(1_000_00L, plan.row("VTI").tradeCents)
        assertEquals(-1_000_00L, plan.row("GLD").tradeCents)
    }

    @Test
    fun `a class's share of an odd cent goes by largest remainder so the class trade is exact`() {
        // Stocks $30 in three equal holdings, Bonds $10; 74.75% stocks = $29.90, a 10-cent sale.
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("A", 10_00L), alloc("B", 10_00L), alloc("C", 10_00L), alloc("BND", 10_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 7_475, AssetClass.BONDS to 2_525),
            assetClasses = mapOf("BND" to AssetClass.BONDS)
        )

        assertEquals(-10L, plan.cls(AssetClass.STOCKS).tradeCents)
        assertEquals(listOf(-4L, -3L, -3L), plan.cls(AssetClass.STOCKS).members.map { it.tradeCents })
        assertEquals(10L, plan.row("BND").tradeCents)
    }

    @Test
    fun `uninvested cash is part of the cash class and shares its trade with cash-class holdings`() {
        // VTI $2,000 stocks; Cash = $1,000 uninvested + $1,000 money market. Target 75/25.
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 2_000_00L), alloc("VMFXX", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 7_500, AssetClass.CASH to 2_500),
            assetClasses = mapOf("VMFXX" to AssetClass.CASH),
            cashCents = 1_000_00L
        )

        val cash = plan.cls(AssetClass.CASH)
        assertEquals(2_000_00L, cash.marketValueCents)
        assertEquals(-1_000_00L, cash.tradeCents)
        assertEquals(listOf("VMFXX", Rebalancing.CASH_KEY), cash.members.map { it.symbol })
        assertEquals(listOf(-500_00L, -500_00L), cash.members.map { it.tradeCents })
        assertEquals(1_000_00L, plan.row("VTI").tradeCents)
        assertEquals(1_000_00L, plan.cashCents)
        // The cash row's suggested change follows the trades made: sell $500 VMFXX, buy $1,000 VTI.
        assertEquals(-500_00L, plan.cashRow.suggestedTradeCents)
        assertEquals(-1_000_00L, cash.suggestedTradeCents)
    }

    @Test
    fun `a cash class with nothing in it takes its trade as uninvested cash`() {
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 9_000, AssetClass.CASH to 1_000),
            assetClasses = emptyMap()
        )

        assertEquals(-100_00L, plan.row("VTI").tradeCents)
        assertEquals(100_00L, plan.cashRow.tradeCents)
        assertEquals(100_00L, plan.cashRow.suggestedTradeCents)
        assertEquals(100_00L, plan.cashRow.targetValueCents)
    }

    @Test
    fun `a class with a target but no holdings shows the buy as unplaced and the cash it raises`() {
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 6_000, AssetClass.BONDS to 4_000),
            assetClasses = emptyMap()
        )

        val bonds = plan.cls(AssetClass.BONDS)
        assertEquals(400_00L, bonds.tradeCents)
        assertEquals(400_00L, bonds.unplacedCents)
        assertEquals(400_00L, bonds.suggestedTradeCents)
        assertTrue(bonds.members.isEmpty())
        assertEquals(-400_00L, plan.row("VTI").tradeCents)
        // Until a bond holding is added the sale's proceeds sit in cash.
        assertEquals(400_00L, plan.cashRow.tradeCents)
        assertEquals(400_00L, plan.cashRow.suggestedTradeCents)
        assertEquals(0L, plan.cls(AssetClass.STOCKS).unplacedCents)
    }

    @Test
    fun `trades under the minimum are held and the class and cash rows follow the trades made`() {
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 3_000_00L), alloc("VXUS", 1_000_00L), alloc("BND", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 6_000, AssetClass.BONDS to 4_000),
            assetClasses = mapOf("BND" to AssetClass.BONDS),
            minTradeCents = 300_00L
        )

        assertEquals(300_00L, plan.minTradeCents)
        assertTrue(plan.row("VXUS").belowMinimum)
        assertEquals(0L, plan.row("VXUS").suggestedTradeCents)
        assertEquals(-250_00L, plan.row("VXUS").tradeCents)
        assertFalse(plan.row("VTI").belowMinimum)
        assertEquals(-1_000_00L, plan.cls(AssetClass.STOCKS).tradeCents)
        assertEquals(-750_00L, plan.cls(AssetClass.STOCKS).suggestedTradeCents)
        assertEquals(1_000_00L, plan.cls(AssetClass.BONDS).suggestedTradeCents)
        assertEquals(-250_00L, plan.cashRow.suggestedTradeCents)
        assertFalse(plan.cashRow.belowMinimum)
    }

    @Test
    fun `class targets that do not total 100 percent give drift but no trades`() {
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("VTI", 1_000_00L)),
            classTargets = mapOf(AssetClass.STOCKS to 6_000),
            assetClasses = emptyMap()
        )

        assertTrue(plan.hasTargets)
        assertFalse(plan.isComplete)
        assertEquals(6_000, plan.targetTotalBasisPoints)
        assertEquals(40.0, plan.cls(AssetClass.STOCKS).driftPercent!!, 1e-9)
        assertTrue(plan.classes.all { it.tradeCents == null && it.suggestedTradeCents == null })
        assertTrue(plan.rows.all { it.tradeCents == null && it.suggestedTradeCents == null })
    }

    @Test
    fun `with no class targets there is no drift`() {
        val plan = Rebalancing.planByClass(listOf(alloc("VTI", 1_000_00L)), emptyMap(), emptyMap())

        assertFalse(plan.hasTargets)
        assertFalse(plan.isComplete)
        assertNull(plan.cls(AssetClass.STOCKS).driftPercent)
        assertEquals(100.0, plan.cls(AssetClass.STOCKS).currentPercent, 1e-9)
    }

    @Test
    fun `nothing held and no cash gives classes but no rows`() {
        val plan = Rebalancing.planByClass(emptyList(), mapOf(AssetClass.STOCKS to 10_000), emptyMap())

        assertTrue(plan.rows.isEmpty())
        assertFalse(plan.isComplete)
        assertEquals(4, plan.classes.size)
    }

    @Test
    fun `splitting a large class trade does not overflow`() {
        // $90 billion: a naive Long trade x value product would overflow.
        val plan = Rebalancing.planByClass(
            allocation = listOf(alloc("A", 6_000_000_000_000L), alloc("B", 3_000_000_000_001L)),
            classTargets = mapOf(AssetClass.STOCKS to 5_000, AssetClass.BONDS to 5_000),
            assetClasses = emptyMap()
        )

        assertEquals(-4_500_000_000_000L, plan.cls(AssetClass.STOCKS).tradeCents)
        assertEquals(listOf(-3_000_000_000_000L, -1_500_000_000_000L), plan.cls(AssetClass.STOCKS).members.map { it.tradeCents })
        assertEquals(4_500_000_000_000L, plan.cashRow.tradeCents)
    }

    @Test
    fun `the symbol plan is unchanged and reports symbol mode`() {
        val plan = Rebalancing.plan(listOf(alloc("VTI", 1_000_00L)), mapOf("VTI" to 10_000))

        assertEquals(TargetMode.SYMBOL, plan.mode)
        assertTrue(plan.classes.isEmpty())
        assertTrue(plan.isComplete)
    }
}
