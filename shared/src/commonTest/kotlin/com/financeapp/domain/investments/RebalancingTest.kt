package com.financeapp.domain.investments

import com.financeapp.domain.model.AssetAllocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rebalancing suggestions against a target allocation (TODO 3.4). */
class RebalancingTest {
    private fun alloc(symbol: String, value: Long, total: Long) =
        AssetAllocation(symbol, null, value, value.toDouble() / total * 100)

    @Test
    fun `with targets totalling 100 percent each symbol gets the trade that brings it to target`() {
        // 75/25 portfolio of $4,000, target 60/40: sell $600 of BIG, buy $600 of SMALL.
        val plan = Rebalancing.plan(
            listOf(alloc("BIG", 3_000_00L, 4_000_00L), alloc("SMALL", 1_000_00L, 4_000_00L)),
            mapOf("BIG" to 6_000, "SMALL" to 4_000)
        )

        assertTrue(plan.isComplete)
        assertEquals(listOf("BIG", "SMALL"), plan.rows.map { it.symbol })
        assertEquals(listOf(-600_00L, 600_00L), plan.rows.map { it.tradeCents })
        assertEquals(listOf(2_400_00L, 1_600_00L), plan.rows.map { it.targetValueCents })
        assertEquals(15.0, plan.rows[0].driftPercent!!, 1e-9)   // 75% now vs 60% target
        assertEquals(-15.0, plan.rows[1].driftPercent!!, 1e-9)
    }

    @Test
    fun `a symbol held in two accounts is one row with the combined value`() {
        val plan = Rebalancing.plan(
            listOf(alloc("VTI", 1_000_00L, 2_000_00L), alloc("VTI", 1_000_00L, 2_000_00L)),
            mapOf("VTI" to 10_000)
        )

        assertEquals(1, plan.rows.size)
        assertEquals(2_000_00L, plan.rows[0].marketValueCents)
        assertEquals(100.0, plan.rows[0].currentPercent, 1e-9)
        assertEquals(0L, plan.rows[0].tradeCents)
    }

    @Test
    fun `a held symbol without a target is sold off and a targeted symbol not held is bought`() {
        val plan = Rebalancing.plan(
            listOf(alloc("OLD", 1_000_00L, 1_000_00L)),
            mapOf("NEW" to 10_000)
        )

        val bySymbol = plan.rows.associateBy { it.symbol }
        assertEquals(-1_000_00L, bySymbol.getValue("OLD").tradeCents)
        assertNull(bySymbol.getValue("OLD").targetBasisPoints)
        assertEquals(1_000_00L, bySymbol.getValue("NEW").tradeCents)
        assertEquals(0L, bySymbol.getValue("NEW").marketValueCents)
    }

    @Test
    fun `targets that do not total 100 percent give no trades`() {
        val plan = Rebalancing.plan(
            listOf(alloc("A", 500_00L, 1_000_00L), alloc("B", 500_00L, 1_000_00L)),
            mapOf("A" to 6_000, "B" to 2_500)
        )

        assertFalse(plan.isComplete)
        assertEquals(8_500, plan.targetTotalBasisPoints)
        assertTrue(plan.rows.all { it.tradeCents == null })
        assertEquals(-10.0, plan.rows.first { it.symbol == "A" }.driftPercent!!, 1e-9) // 50% vs 60%: drift still shown
    }

    @Test
    fun `no targets means no plan`() {
        val plan = Rebalancing.plan(listOf(alloc("A", 100L, 100L)), emptyMap())

        assertFalse(plan.hasTargets)
        assertFalse(plan.isComplete)
        assertNull(plan.rows.single().driftPercent)
    }

    @Test
    fun `target values round to the cent and the trades net to zero`() {
        // $100.01 split three ways: 33.33 / 33.33 / 33.34 percent.
        val plan = Rebalancing.plan(
            listOf(alloc("A", 100_01L, 100_01L), alloc("B", 0L, 100_01L), alloc("C", 0L, 100_01L)),
            mapOf("A" to 3_333, "B" to 3_333, "C" to 3_334)
        )

        assertEquals(100_01L, plan.rows.sumOf { it.targetValueCents!! })
        assertEquals(0L, plan.rows.sumOf { it.tradeCents!! })
    }
}
