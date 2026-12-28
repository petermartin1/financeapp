package com.financeapp.randomized

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** Each rule must catch the damage it is there for, or a clean random run would prove nothing (TODO 7.6). */
class LedgerRulesTest {

    private fun txn(
        id: Long, amount: Long, account: Long = 1, transferId: Long? = null, cleared: Boolean = false, reconciled: Boolean = false
    ) = TxnRow(id, account, LocalDate(2026, 3, 1), amount, null, null, null, cleared, reconciled, transferId, null, null, null)

    private fun lot(id: Long, shares: Double, cost: Long) = LotRow(id, 1, 0, shares, cost, false)

    private fun sale(id: Long, proceeds: Long, cashId: Long?, shares: Double = 1.0) =
        SaleRow(id, 1, "AAA", 0, 0, shares, 100, proceeds, 1, 1, cashId, false)

    private val sound = LedgerSnapshot(
        txns = listOf(
            txn(1, -500, transferId = 2), txn(2, 500, account = 2, transferId = 1), txn(3, -300, cleared = true, reconciled = true), txn(4, 90)
        ).associateBy { it.id },
        splits = listOf(SplitRow(1, 3, null, -100), SplitRow(2, 3, null, -200)).associateBy { it.id },
        holdings = mapOf(1L to HoldingRow(1, 1, "AAA", 3.5, 700)),
        lots = listOf(lot(1, 1.5, 300), lot(2, 2.0, 400)).associateBy { it.id },
        sales = listOf(sale(1, 40, cashId = 4), sale(2, 50, cashId = 4)).associateBy { it.id }
    )

    private fun rules(s: LedgerSnapshot, balances: Map<Long, Long> = mapOf(1L to s.balance(1), 2L to s.balance(2))) =
        brokenRules(s, balances).map { it.substringBefore(':') }.distinct()

    private fun withTxn(row: TxnRow) = sound.copy(txns = sound.txns + (row.id to row))

    @Test
    fun `a sound ledger breaks no rule`() = assertEquals(emptyList(), rules(sound))

    @Test
    fun `a balance that isn't the expected one is caught`() =
        assertEquals(listOf("BALANCE"), rules(sound, mapOf(1L to -709L, 2L to 500L)))

    @Test
    fun `a transfer side pointing at a missing or unlinked row is caught`() {
        assertEquals(listOf("TRANSFER_LINK"), rules(sound.copy(txns = sound.txns - 2L)))
        assertEquals(listOf("TRANSFER_LINK"), rules(withTxn(txn(2, 500, account = 2))))
    }

    @Test
    fun `transfer sides with different amounts are caught`() =
        assertEquals(listOf("TRANSFER_AMOUNT"), rules(withTxn(txn(2, 499, account = 2, transferId = 1))))

    @Test
    fun `a transfer within one account is caught`() =
        assertEquals(listOf("TRANSFER_ACCOUNT"), rules(withTxn(txn(2, 500, account = 1, transferId = 1))))

    @Test
    fun `split lines that don't add up are caught`() =
        assertEquals(listOf("SPLIT_SUM"), rules(sound.copy(splits = sound.splits - 2L)))

    @Test
    fun `reconciled but not cleared is caught`() =
        assertEquals(listOf("RECONCILED_NOT_CLEARED"), rules(withTxn(txn(4, 90, reconciled = true))))

    @Test
    fun `a holding that disagrees with its lots is caught`() {
        assertEquals(listOf("HOLDING_SHARES"), rules(sound.copy(holdings = mapOf(1L to HoldingRow(1, 1, "AAA", 3.4, 700)))))
        assertEquals(listOf("HOLDING_COST"), rules(sound.copy(holdings = mapOf(1L to HoldingRow(1, 1, "AAA", 3.5, 701)))))
    }

    @Test
    fun `an empty lot is caught`() =
        assertEquals(listOf("LOT"), rules(sound.copy(lots = sound.lots + (3L to lot(3, 0.0, 0)))))

    // TODO 3.7

    private fun cover(id: Long, short: Long, start: Long, date: Long, proceeds: Long, cost: Long, cashId: Long?) =
        GainRow(id, 1, "AAA", true, start, date, 1.0, proceeds, cost, short, id, "C$id", cashId)

    /** Two short sales of 90 (cash row 4): the first covered for 300 (row 3), the second half covered. */
    private val withShorts = sound.copy(
        sales = emptyMap(),
        shorts = listOf(ShortRow(1, 1, "AAA", 10, 0.0, 0, 90, "S1", 4), ShortRow(2, 1, "AAA", 20, 1.0, 45, 90, "S2", 4)).associateBy { it.id },
        gains = listOf(cover(1, 1, 10, 30, 90, 300, 3), cover(2, 2, 20, 40, 45, 7, null)).associateBy { it.id }
    )

    @Test
    fun `damaged short sales and covers are caught`() {
        fun short(row: ShortRow) = rules(withShorts.copy(shorts = withShorts.shorts + (row.id to row)))
        fun gain(row: GainRow) = rules(withShorts.copy(gains = withShorts.gains + (row.id to row)))
        val open = withShorts.shorts.getValue(2)

        assertEquals(emptyList(), rules(withShorts))
        assertEquals(listOf("SHORT"), short(open.copy(shares = -1.0)))
        assertEquals(listOf("SHORT"), short(open.copy(shares = 0.0)))
        assertEquals(listOf("SHORT_PROCEEDS"), short(open.copy(proceeds = 44)))
        assertEquals(listOf("SHORT_CASH"), short(open.copy(cashId = 1)))
        assertEquals(listOf("COVER_CASH"), gain(cover(1, 1, 10, 30, 90, 299, 3)))
        assertEquals(listOf("COVER_ORDER"), gain(cover(2, 2, 20, 25, 45, 7, null)))
        assertEquals(listOf("GAIN"), gain(cover(1, 1, 10, 9, 90, 300, 3)))
        assertEquals(listOf("GAIN"), rules(withShorts.copy(gains = withShorts.gains + (3L to GainRow(3, 1, "AAA", false, 0, 5, 1.0, 0, 0, 1, 3, "R", 4)))))
    }

    @Test
    fun `a deposit that isn't the sale's proceeds is caught`() =
        assertEquals(listOf("SALE_CASH"), rules(sound.copy(sales = sound.sales - 2L)))

    @Test
    fun `an empty sale row is caught`() =
        assertEquals(listOf("SALE"), rules(sound.copy(sales = sound.sales + (3L to sale(3, 0, cashId = 4, shares = 0.0)))))
}
