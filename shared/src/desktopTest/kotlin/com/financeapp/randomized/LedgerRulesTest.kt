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

    @Test
    fun `a deposit that isn't the sale's proceeds is caught`() =
        assertEquals(listOf("SALE_CASH"), rules(sound.copy(sales = sound.sales - 2L)))

    @Test
    fun `an empty sale row is caught`() =
        assertEquals(listOf("SALE"), rules(sound.copy(sales = sound.sales + (3L to sale(3, 0, cashId = 4, shares = 0.0)))))
}
