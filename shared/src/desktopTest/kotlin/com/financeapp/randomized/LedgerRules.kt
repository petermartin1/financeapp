package com.financeapp.randomized

import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.OtherGains
import com.financeapp.db.schema.ShortSales
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.time.toCalendarDate
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.math.abs
import kotlin.math.max

/*
 * What must hold in any ledger, whatever was done to it (TODO 7.6). The rows are read straight from
 * the tables, not through the repositories under test.
 */

internal data class TxnRow(
    val id: Long, val accountId: Long, val date: LocalDate, val amount: Long, val categoryId: Long?,
    val payeeId: Long?, val memo: String?, val isCleared: Boolean, val isReconciled: Boolean,
    val transferId: Long?, val importId: String?, val type: String?, val loanPaymentId: Long?
)

internal data class SplitRow(val id: Long, val transactionId: Long, val categoryId: Long?, val amount: Long)

internal data class HoldingRow(val id: Long, val accountId: Long, val symbol: String, val shares: Double, val cost: Long)

internal data class LotRow(
    val id: Long, val holdingId: Long, val acquired: Long, val shares: Double, val cost: Long, val dateUnknown: Boolean
)

internal data class SaleRow(
    val id: Long, val accountId: Long, val symbol: String, val acquired: Long, val saleDate: Long, val shares: Double,
    val cost: Long, val proceeds: Long, val groupId: Long?, val lotId: Long?, val cashId: Long?, val dateUnknown: Boolean
)

/** A short sale: [shares] and [proceeds] are the part still open (TODO 3.7). */
internal data class ShortRow(
    val id: Long, val accountId: Long, val symbol: String, val opened: Long, val shares: Double, val proceeds: Long,
    val soldProceeds: Long, val importId: String?, val cashId: Long?
)

/** A cover of a short sale, or a return of capital above cost (TODO 3.7). */
internal data class GainRow(
    val id: Long, val accountId: Long, val symbol: String, val isCover: Boolean, val start: Long, val date: Long, val shares: Double,
    val proceeds: Long, val cost: Long, val sourceId: Long, val groupId: Long?, val importId: String?, val cashId: Long?
)

/** Every row that holds money or shares, by id. Timestamps are left out, so equal snapshots mean nothing changed. */
internal data class LedgerSnapshot(
    val txns: Map<Long, TxnRow>,
    val splits: Map<Long, SplitRow>,
    val holdings: Map<Long, HoldingRow>,
    val lots: Map<Long, LotRow>,
    val sales: Map<Long, SaleRow>,
    val shorts: Map<Long, ShortRow> = emptyMap(),
    val gains: Map<Long, GainRow> = emptyMap()
) {
    val splitsByTxn: Map<Long, List<SplitRow>> by lazy { splits.values.groupBy { it.transactionId } }
    val lotsByHolding: Map<Long, List<LotRow>> by lazy { lots.values.groupBy { it.holdingId } }

    fun balance(accountId: Long): Long = txns.values.filter { it.accountId == accountId }.sumOf { it.amount }
}

internal fun Database.ledgerSnapshot(): LedgerSnapshot = transaction(this) {
    LedgerSnapshot(
        txns = Transactions.selectAll().map {
            TxnRow(
                it[Transactions.id].value.toLong(), it[Transactions.accountId].value.toLong(), it[Transactions.date].toCalendarDate(),
                it[Transactions.amount], it[Transactions.categoryId]?.value?.toLong(), it[Transactions.payeeId]?.value?.toLong(),
                it[Transactions.memo], it[Transactions.isCleared], it[Transactions.isReconciled],
                it[Transactions.transferId]?.value?.toLong(), it[Transactions.importId], it[Transactions.transactionType],
                it[Transactions.loanPaymentId]?.value?.toLong()
            )
        }.associateBy { it.id },
        splits = SplitItems.selectAll().map {
            SplitRow(it[SplitItems.id].value.toLong(), it[SplitItems.transactionId].value.toLong(),
                it[SplitItems.categoryId]?.value?.toLong(), it[SplitItems.amount])
        }.associateBy { it.id },
        holdings = Holdings.selectAll().map {
            HoldingRow(it[Holdings.id].value.toLong(), it[Holdings.accountId].value.toLong(), it[Holdings.symbol],
                it[Holdings.shares], it[Holdings.costBasis])
        }.associateBy { it.id },
        lots = HoldingLots.selectAll().map {
            LotRow(it[HoldingLots.id].value.toLong(), it[HoldingLots.holdingId].value.toLong(), it[HoldingLots.acquiredDate],
                it[HoldingLots.shares], it[HoldingLots.costBasis], it[HoldingLots.dateUnknown])
        }.associateBy { it.id },
        sales = LotSales.selectAll().map {
            SaleRow(it[LotSales.id].value.toLong(), it[LotSales.accountId].value.toLong(), it[LotSales.symbol],
                it[LotSales.acquiredDate], it[LotSales.saleDate], it[LotSales.shares], it[LotSales.costBasis],
                it[LotSales.proceeds], it[LotSales.saleGroupId]?.toLong(), it[LotSales.lotId]?.toLong(),
                it[LotSales.cashTransactionId]?.toLong(), it[LotSales.dateUnknown])
        }.associateBy { it.id },
        shorts = ShortSales.selectAll().map {
            ShortRow(it[ShortSales.id].value.toLong(), it[ShortSales.accountId].value.toLong(), it[ShortSales.symbol],
                it[ShortSales.openedDate], it[ShortSales.shares], it[ShortSales.proceeds], it[ShortSales.soldProceeds],
                it[ShortSales.importId], it[ShortSales.cashTransactionId]?.toLong())
        }.associateBy { it.id },
        gains = OtherGains.selectAll().map {
            GainRow(it[OtherGains.id].value.toLong(), it[OtherGains.accountId].value.toLong(), it[OtherGains.symbol],
                it[OtherGains.kind] == "COVER", it[OtherGains.startDate], it[OtherGains.gainDate], it[OtherGains.shares],
                it[OtherGains.proceeds], it[OtherGains.costBasis], it[OtherGains.sourceId].toLong(), it[OtherGains.groupId]?.toLong(),
                it[OtherGains.importId], it[OtherGains.cashTransactionId]?.toLong())
        }.associateBy { it.id }
    )
}

internal fun sameShares(a: Double, b: Double) = abs(a - b) <= 1e-6 * max(1.0, max(abs(a), abs(b)))

/**
 * Every rule [s] breaks, each as "RULE: details"; empty when the ledger is sound. [expectedBalances]
 * (account id to cents) is what the caller worked out itself, not something read from the app.
 */
internal fun brokenRules(s: LedgerSnapshot, expectedBalances: Map<Long, Long>): List<String> = buildList {
    for ((account, expected) in expectedBalances) {
        val actual = s.balance(account)
        if (actual != expected) add("BALANCE: account $account holds $actual cents, expected $expected")
    }
    s.txns.values.map { it.accountId }.toSet().minus(expectedBalances.keys).forEach { add("BALANCE: transactions in unknown account $it") }

    for (t in s.txns.values) {
        if (t.isReconciled && !t.isCleared) add("RECONCILED_NOT_CLEARED: transaction ${t.id}")
        val otherId = t.transferId ?: continue
        val other = s.txns[otherId]
        when {
            other == null -> add("TRANSFER_LINK: ${t.id} points at missing $otherId")
            other.transferId != t.id -> add("TRANSFER_LINK: ${t.id} points at $otherId, which points at ${other.transferId}")
            other.amount != -t.amount -> add("TRANSFER_AMOUNT: ${t.id} is ${t.amount} but $otherId is ${other.amount}")
            other.accountId == t.accountId -> add("TRANSFER_ACCOUNT: ${t.id} and $otherId are both in account ${t.accountId}")
        }
    }

    for ((txnId, lines) in s.splitsByTxn) {
        val total = s.txns[txnId]?.amount
        val sum = lines.sumOf { it.amount }
        if (sum != total) add("SPLIT_SUM: transaction $txnId is $total but its lines add up to $sum")
    }

    for (lot in s.lots.values) {
        if (!lot.shares.isFinite() || lot.shares <= 0.0) add("LOT: lot ${lot.id} has ${lot.shares} shares")
        if (lot.cost < 0) add("LOT: lot ${lot.id} cost ${lot.cost}")
    }
    for (h in s.holdings.values) {
        // A holding entered before lots existed has none until it is first opened.
        val lots = s.lotsByHolding[h.id] ?: continue
        val shares = lots.sumOf { it.shares }
        val cost = lots.sumOf { it.cost }
        if (!sameShares(h.shares, shares)) add("HOLDING_SHARES: ${h.symbol} says ${h.shares}, its lots hold $shares")
        if (h.cost != cost) add("HOLDING_COST: ${h.symbol} says ${h.cost}, its lots cost $cost")
    }

    for ((group, rows) in s.sales.values.groupBy { it.groupId ?: it.id }) {
        rows.filter { it.shares <= 0.0 || it.cost < 0 || it.proceeds < 0 }.forEach { add("SALE: negative or empty sale row $it") }
        val credit = rows.firstNotNullOfOrNull { it.cashId }?.let(s.txns::get) ?: continue
        val proceeds = rows.sumOf { it.proceeds }
        if (credit.amount != proceeds) add("SALE_CASH: sale $group brought $proceeds but its deposit is ${credit.amount}")
    }

    val covers = s.gains.values.filter { it.isCover }
    for (short in s.shorts.values) {
        if (short.accountId !in expectedBalances) add("SHORT: $short is in an unknown account")
        if (!short.shares.isFinite() || short.shares < 0.0 || short.proceeds < 0) add("SHORT: negative short sale $short")
        if (short.shares == 0.0 && short.proceeds != 0L) add("SHORT: $short is covered but has proceeds left")
        val covered = covers.filter { it.sourceId == short.id }.sumOf { it.proceeds }
        if (short.proceeds + covered != short.soldProceeds) add("SHORT_PROCEEDS: $short brought ${short.soldProceeds} but ${short.proceeds} is left after covers of $covered")
        s.txns[short.cashId]?.let { if (it.amount != short.soldProceeds) add("SHORT_CASH: $short but its cash is ${it.amount}") }
    }
    for (g in s.gains.values) {
        if (g.accountId !in expectedBalances) add("GAIN: $g is in an unknown account")
        if (!g.shares.isFinite() || g.shares <= 0.0 || g.proceeds < 0 || g.cost < 0) add("GAIN: negative or empty $g")
        if (!g.isCover && (g.proceeds == 0L || g.cost != 0L)) add("GAIN: not an excess over cost $g")
        if (g.isCover && (s.shorts[g.sourceId]?.symbol != g.symbol || g.date < g.start)) add("GAIN: $g doesn't fit its short sale ${s.shorts[g.sourceId]}")
    }
    for ((group, rows) in covers.groupBy { it.groupId }) {
        val paid = s.txns[rows.first().cashId]?.amount ?: continue
        if (paid != -rows.sumOf { it.cost }) add("COVER_CASH: cover $group cost ${rows.sumOf { it.cost }} but its cash is $paid")
    }
    // Oldest first: a later cover never closes an older short sale than an earlier cover did.
    for (rows in covers.groupBy { it.accountId to it.symbol }.values) {
        rows.sortedWith(compareBy({ it.date }, { it.id })).zipWithNext { a, b ->
            if (b.start < a.start) add("COVER_ORDER: $b closed an older short sale than $a")
        }
    }
}
