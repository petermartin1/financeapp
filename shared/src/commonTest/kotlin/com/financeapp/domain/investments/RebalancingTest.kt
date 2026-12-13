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

    // --- Uninvested cash and a minimum trade (TODO 3.8) ---

    @Test
    fun `the accounts' cash is a row of its own and counts toward the total`() {
        // $3,000 of A plus $1,000 cash, target A 100%: invest the cash.
        val plan = Rebalancing.plan(listOf(alloc("A", 3_000_00L, 3_000_00L)), mapOf("A" to 10_000), cashCents = 1_000_00L)

        assertTrue(plan.isComplete)
        assertEquals(listOf("A", Rebalancing.CASH_KEY), plan.rows.map { it.symbol })
        val (a, cash) = plan.rows
        assertTrue(cash.isCash)
        assertFalse(a.isCash)
        assertEquals(1_000_00L, cash.marketValueCents)
        assertEquals(75.0, a.currentPercent, 1e-9)
        assertEquals(25.0, cash.currentPercent, 1e-9)
        assertEquals(4_000_00L, a.targetValueCents)
        assertEquals(1_000_00L, a.tradeCents)
        assertEquals(0L, cash.targetValueCents)
        assertEquals(-1_000_00L, cash.tradeCents)       // cash goes down by what is bought
        assertEquals(25.0, cash.driftPercent!!, 1e-9)   // no cash target counts as 0%
    }

    @Test
    fun `a cash target keeps that share of the portfolio in cash`() {
        val plan = Rebalancing.plan(
            listOf(alloc("A", 3_000_00L, 3_000_00L)),
            mapOf("A" to 9_000, Rebalancing.CASH_KEY to 1_000),
            cashCents = 1_000_00L
        )

        val bySymbol = plan.rows.associateBy { it.symbol }
        assertEquals(600_00L, bySymbol.getValue("A").tradeCents)
        assertEquals(400_00L, bySymbol.getValue(Rebalancing.CASH_KEY).targetValueCents)
        assertEquals(-600_00L, bySymbol.getValue(Rebalancing.CASH_KEY).tradeCents)
        assertEquals(1_000, bySymbol.getValue(Rebalancing.CASH_KEY).targetBasisPoints)
    }

    @Test
    fun `no cash and no cash target means no cash row`() {
        val plan = Rebalancing.plan(listOf(alloc("A", 100L, 100L)), mapOf("A" to 10_000), cashCents = 0L)

        assertEquals(listOf("A"), plan.rows.map { it.symbol })
    }

    @Test
    fun `a cash target with no cash shows a zero cash row that sales fill`() {
        val plan = Rebalancing.plan(
            listOf(alloc("A", 1_000_00L, 1_000_00L)),
            mapOf("A" to 8_000, Rebalancing.CASH_KEY to 2_000)
        )

        val cash = plan.rows.single { it.isCash }
        assertEquals(0L, cash.marketValueCents)
        assertEquals(200_00L, cash.tradeCents)
        assertEquals(-200_00L, plan.rows.single { it.symbol == "A" }.tradeCents)
    }

    @Test
    fun `negative cash is a shortfall the sales cover`() {
        // $1,000 of A with the cash account $200 overdrawn: sell $200 to bring cash back to 0.
        val plan = Rebalancing.plan(listOf(alloc("A", 1_000_00L, 1_000_00L)), mapOf("A" to 10_000), cashCents = -200_00L)

        assertEquals(-200_00L, plan.rows.single { it.symbol == "A" }.tradeCents)
        assertEquals(200_00L, plan.rows.single { it.isCash }.tradeCents)
    }

    @Test
    fun `no trades when cash and holdings net to nothing`() {
        val plan = Rebalancing.plan(listOf(alloc("A", 100_00L, 100_00L)), mapOf("A" to 10_000), cashCents = -100_00L)

        assertFalse(plan.isComplete)
        assertTrue(plan.rows.all { it.tradeCents == null })
    }

    @Test
    fun `trades under the minimum are held and the rest still net to zero`() {
        // 75/25 of $4,000 against 60/40: both trades are $600, under a $700 minimum.
        val plan = Rebalancing.plan(
            listOf(alloc("BIG", 3_000_00L, 4_000_00L), alloc("SMALL", 1_000_00L, 4_000_00L)),
            mapOf("BIG" to 6_000, "SMALL" to 4_000),
            minTradeCents = 700_00L
        )

        assertTrue(plan.isComplete)
        assertEquals(listOf(-600_00L, 600_00L), plan.rows.map { it.tradeCents })   // what reaching target takes
        assertTrue(plan.rows.all { it.belowMinimum })
        assertEquals(listOf(0L, 0L), plan.rows.map { it.suggestedTradeCents })
    }

    @Test
    fun `a trade exactly at the minimum is made`() {
        val plan = Rebalancing.plan(
            listOf(alloc("BIG", 3_000_00L, 4_000_00L), alloc("SMALL", 1_000_00L, 4_000_00L)),
            mapOf("BIG" to 6_000, "SMALL" to 4_000),
            minTradeCents = 600_00L
        )

        assertTrue(plan.rows.none { it.belowMinimum })
        assertEquals(listOf(-600_00L, 600_00L), plan.rows.map { it.suggestedTradeCents })
    }

    @Test
    fun `with cash counted a held trade leaves its amount in cash`() {
        // A $2,900, B $2,000, cash $100; target A 60 / B 40: buy $100 of A from cash.
        // A $200 minimum holds that buy, so the cash stays put.
        val holdings = listOf(alloc("A", 2_900_00L, 4_900_00L), alloc("B", 2_000_00L, 4_900_00L))
        val targets = mapOf("A" to 6_000, "B" to 4_000)

        val noMinimum = Rebalancing.plan(holdings, targets, cashCents = 100_00L)
        assertEquals(listOf(100_00L, 0L, -100_00L), noMinimum.rows.map { it.suggestedTradeCents })

        val withMinimum = Rebalancing.plan(holdings, targets, cashCents = 100_00L, minTradeCents = 200_00L)
        val a = withMinimum.rows.single { it.symbol == "A" }
        assertTrue(a.belowMinimum)
        assertEquals(100_00L, a.tradeCents)
        assertEquals(0L, a.suggestedTradeCents)
        val cash = withMinimum.rows.single { it.isCash }
        assertFalse(cash.belowMinimum)                 // the cash row is never held back
        assertEquals(0L, cash.suggestedTradeCents)     // nothing bought, so cash is unchanged
        assertEquals(-100_00L, cash.tradeCents)
    }

    @Test
    fun `an on-target row is not flagged as under the minimum`() {
        val plan = Rebalancing.plan(listOf(alloc("A", 100_00L, 100_00L)), mapOf("A" to 10_000), minTradeCents = 50_00L)

        assertFalse(plan.rows.single().belowMinimum)
        assertEquals(0L, plan.rows.single().suggestedTradeCents)
    }
}
