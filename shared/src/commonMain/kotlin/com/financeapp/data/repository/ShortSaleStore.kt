package com.financeapp.data.repository

import com.financeapp.db.schema.DeletedTradeRows
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.OtherGains
import com.financeapp.db.schema.ShortSales
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.OtherGainKind
import com.financeapp.domain.model.ShortSale
import com.financeapp.domain.time.toCalendarDate
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.math.round
import kotlin.time.Clock

/*
 * Short sales, the covers matched to them, and gains from returns of capital above cost (TODO 3.7).
 * InvestmentRepositoryImpl decides when; these read and write the rows. Call them all inside a DB transaction.
 */

/** Shares are Doubles; anything within this of zero is nothing left. */
private const val SHARE_EPSILON = 1e-6

private const val UNDO_COVERS_FIRST = "Covers go to the oldest short sale first. Undo the covers since then under Short trades " +
    "on the Investments screen, import this file again, then import those covers again."

private fun ofSymbol(accountId: Int, symbol: String) = (ShortSales.accountId eq accountId) and (ShortSales.symbol eq symbol)

private fun coversOf(accountId: Int, symbol: String) =
    (OtherGains.accountId eq accountId) and (OtherGains.symbol eq symbol) and (OtherGains.kind eq OtherGainKind.COVER.name)

/** Open short sales opened by [date] (before it, if [strictlyBefore]), oldest first. */
private fun openShorts(accountId: Int, symbol: String, date: Long, strictlyBefore: Boolean = false): List<ResultRow> =
    ShortSales.selectAll()
        .where {
            ofSymbol(accountId, symbol) and (ShortSales.shares greater 0.0) and
                (if (strictlyBefore) ShortSales.openedDate less date else ShortSales.openedDate lessEq date)
        }
        .orderBy(ShortSales.openedDate to SortOrder.ASC, ShortSales.id to SortOrder.ASC)
        .toList()

/** Why a short sale on [date] can't be recorded, or null: a recorded cover was matched to a later one. */
internal fun shortSaleProblem(accountId: Int, symbol: String, date: Long): String? {
    val cover = OtherGains.selectAll()
        .where { coversOf(accountId, symbol) and (OtherGains.gainDate greaterEq date) and (OtherGains.startDate greater date) }
        .limit(1).firstOrNull() ?: return null
    return "a cover on ${cover[OtherGains.gainDate].toCalendarDate()} is already matched to a later short sale. $UNDO_COVERS_FIRST"
}

/** Records [shares] (in today's count; the file said [soldShares]) sold short for [proceeds]. */
internal fun recordShortSale(
    accountId: Int, symbol: String, name: String?, shares: Double, soldShares: Double, proceeds: Long,
    date: Long, importId: String, cashId: Int
) {
    ShortSales.insertAndGetId {
        it[ShortSales.accountId] = accountId
        it[ShortSales.symbol] = symbol
        it[ShortSales.name] = name?.ifBlank { null }
        it[openedDate] = date
        it[ShortSales.shares] = shares
        it[ShortSales.proceeds] = proceeds
        it[ShortSales.soldShares] = soldShares
        it[soldProceeds] = proceeds
        it[ShortSales.importId] = importId
        it[cashTransactionId] = cashId
        it[recordedAt] = Clock.System.now().toEpochMilliseconds()
    }
}

/**
 * Why [shares] can't be covered on [date], or null. [splitFactor] is today's shares per share on
 * [date]: a file from before a recorded split counts pre-split shares, the open short sales don't.
 */
internal fun coverProblem(accountId: Int, symbol: String, shares: Double, splitFactor: Double, date: Long): String? {
    val open = openShorts(accountId, symbol, date).sumOf { it[ShortSales.shares] } / splitFactor
    if (open <= SHARE_EPSILON) return "no short sale of $symbol is open in this account on that date. Import the short sale, then import this again."
    if (shares > open + SHARE_EPSILON) {
        return "covers ${shareText(shares)} shares but only ${shareText(open)} were sold short. Import the earlier short sales, then import this again."
    }
    val later = OtherGains.selectAll()
        .where { coversOf(accountId, symbol) and (OtherGains.gainDate greater date) and (OtherGains.startDate lessEq date) }
        .limit(1).firstOrNull() ?: return null
    return "a cover on ${later[OtherGains.gainDate].toCalendarDate()} is already recorded. $UNDO_COVERS_FIRST"
}

/** Matches [shares] bought back for [cost] to the oldest open short sales. Call after [coverProblem] found none. */
internal fun recordCover(
    accountId: Int, symbol: String, shares: Double, splitFactor: Double, cost: Long, date: Long, importId: String, cashId: Int
) {
    val wanted = shares * splitFactor
    var left = wanted
    var costLeft = cost
    val now = Clock.System.now().toEpochMilliseconds()
    val ids = mutableListOf<Int>()
    for (short in openShorts(accountId, symbol, date)) {
        if (left <= SHARE_EPSILON) break
        val open = short[ShortSales.shares]
        val usesUp = open - left <= SHARE_EPSILON
        val take = if (usesUp) open else left
        val isLast = left - take <= SHARE_EPSILON
        // Split by shares, the last slice taking the remainder, so the pieces add up to the cent.
        val proceeds = if (usesUp) short[ShortSales.proceeds] else round(short[ShortSales.proceeds] * (take / open)).toLong()
        val paid = if (isLast) costLeft else minOf(costLeft, round(cost * (take / wanted)).toLong())
        ids += OtherGains.insertAndGetId {
            it[OtherGains.accountId] = accountId
            it[OtherGains.symbol] = symbol
            it[kind] = OtherGainKind.COVER.name
            it[startDate] = short[ShortSales.openedDate]
            it[gainDate] = date
            it[OtherGains.shares] = take / splitFactor
            it[OtherGains.proceeds] = proceeds
            it[costBasis] = paid
            it[sourceId] = short[ShortSales.id].value
            it[OtherGains.importId] = importId
            it[cashTransactionId] = cashId
            it[recordedAt] = now
        }.value
        ShortSales.update({ ShortSales.id eq short[ShortSales.id] }) {
            it[ShortSales.shares] = if (usesUp) 0.0 else open - take
            it[ShortSales.proceeds] = short[ShortSales.proceeds] - proceeds
        }
        left -= take
        costLeft -= paid
    }
    OtherGains.update({ OtherGains.id inList ids }) { it[groupId] = ids.first() }
}

/** Whether a short sale of [symbol] opened before [date] is open, and so changes with a split on [date]. */
internal fun hasOpenShortBefore(accountId: Int, symbol: String, date: Long): Boolean =
    openShorts(accountId, symbol, date, strictlyBefore = true).isNotEmpty()

/** The shares owed on short sales opened before [date]. */
internal fun openShortShares(accountId: Int, symbol: String, date: Long): Double =
    openShorts(accountId, symbol, date, strictlyBefore = true).sumOf { it[ShortSales.shares] }

/** The first cover on or after [date] of a short sale opened before it, or null: its shares were counted after a split on [date]. */
internal fun coveredSince(accountId: Int, symbol: String, date: Long): Long? = OtherGains.select(OtherGains.gainDate)
    .where { coversOf(accountId, symbol) and (OtherGains.gainDate greaterEq date) and (OtherGains.startDate less date) }
    .minOfOrNull { it[OtherGains.gainDate] }

/** A split on [date]: [ratio] times the shares are owed, for the same proceeds. */
internal fun splitOpenShorts(accountId: Int, symbol: String, date: Long, ratio: Double) {
    for (short in openShorts(accountId, symbol, date, strictlyBefore = true)) {
        ShortSales.update({ ShortSales.id eq short[ShortSales.id] }) { it[shares] = short[shares] * ratio }
    }
}

/** Those of [importIds] whose short sale or cover is recorded, whatever became of its register row. */
internal fun shortTradeIds(accountId: Int, importIds: List<String>): Set<String> = importIds.chunked(1000).flatMap { chunk ->
    ShortSales.select(ShortSales.importId).where { (ShortSales.accountId eq accountId) and (ShortSales.importId inList chunk) }
        .mapNotNull { it[ShortSales.importId] } +
        OtherGains.select(OtherGains.importId)
            .where { (OtherGains.accountId eq accountId) and (OtherGains.kind eq OtherGainKind.COVER.name) and (OtherGains.importId inList chunk) }
            .mapNotNull { it[OtherGains.importId] }
}.toSet()

/** Symbols the account has ever sold short, and the register rows of those trades. */
internal fun shortTradeRows(accountId: Int): Pair<Set<String>, Set<Int>> {
    val sales = ShortSales.selectAll().where { ShortSales.accountId eq accountId }.toList()
    val covers = OtherGains.select(OtherGains.cashTransactionId)
        .where { (OtherGains.accountId eq accountId) and (OtherGains.kind eq OtherGainKind.COVER.name) and OtherGains.cashTransactionId.isNotNull() }
        .mapNotNull { it[OtherGains.cashTransactionId] }
    return sales.map { it[ShortSales.symbol] }.toSet() to (sales.mapNotNull { it[ShortSales.cashTransactionId] } + covers).toSet()
}

/** Undoes the short sale [id]; throws, having written nothing, when it can't be. Returns whether a register row went. */
internal fun deleteShortSale(id: Int): Boolean {
    val short = ShortSales.selectAll().where { ShortSales.id eq id }.singleOrNull()
        ?: throw IllegalArgumentException("That short sale no longer exists.")
    val covered = OtherGains.selectAll().where { (OtherGains.kind eq OtherGainKind.COVER.name) and (OtherGains.sourceId eq id) }.any()
    require(!covered) { "Some of this ${short[ShortSales.symbol]} short sale has been covered. Undo its covers first." }
    val cashId = undoableCashRow(short[ShortSales.cashTransactionId], short[ShortSales.accountId].value, "Sell short ${short[ShortSales.symbol]}")
    ShortSales.deleteWhere { ShortSales.id eq id }
    forgetCashRow(short[ShortSales.cashTransactionId], short[ShortSales.accountId].value)
    return cashId != null
}

/**
 * Undoes the cover that row [id] belongs to, in today's shares: [splitFactor] gives today's shares per
 * share for an account, symbol and date. Throws and returns as [deleteShortSale].
 */
internal fun deleteCover(id: Int, splitFactor: (Int, String, Long) -> Double): Boolean {
    val row = OtherGains.selectAll().where { (OtherGains.id eq id) and (OtherGains.kind eq OtherGainKind.COVER.name) }.singleOrNull()
        ?: throw IllegalArgumentException("That cover no longer exists.")
    val accountId = row[OtherGains.accountId].value
    val symbol = row[OtherGains.symbol]
    val date = row[OtherGains.gainDate]
    val rows = OtherGains.selectAll().where { OtherGains.groupId eq row[OtherGains.groupId] }.toList()
    val later = OtherGains.selectAll()
        .where { coversOf(accountId, symbol) and (OtherGains.gainDate greaterEq date) }
        .any { it[OtherGains.gainDate] > date || it[OtherGains.id].value > rows.maxOf { r -> r[OtherGains.id].value } }
    require(!later) { "A later cover of $symbol is recorded, and covers go to the oldest short sale first. Undo the later cover first." }
    val cashId = undoableCashRow(row[OtherGains.cashTransactionId], accountId, "Buy to cover $symbol")
    val factor = splitFactor(accountId, symbol, date)
    for (part in rows) {
        val short = ShortSales.selectAll().where { ShortSales.id eq part[OtherGains.sourceId] }.single()
        ShortSales.update({ ShortSales.id eq short[ShortSales.id] }) {
            it[shares] = short[shares] + part[OtherGains.shares] * factor
            it[proceeds] = short[proceeds] + part[OtherGains.proceeds]
        }
    }
    OtherGains.deleteWhere { OtherGains.id inList rows.map { it[OtherGains.id].value } }
    forgetCashRow(row[OtherGains.cashTransactionId], accountId)
    return cashId != null
}

/** The trade's register row [id] if it is still there; throws when removing it would upset something else. */
private fun undoableCashRow(id: Int?, accountId: Int, label: String): Int? {
    val row = id?.let { Transactions.selectAll().where { Transactions.id eq it }.singleOrNull() } ?: return null
    require(row[Transactions.accountId].value == accountId) {
        "The $label transaction has been moved to another account. Move it back or delete it before undoing the trade."
    }
    require(!row[Transactions.isReconciled]) {
        "The $label transaction has been reconciled. Unreconcile it in the register before undoing the trade."
    }
    require(row[Transactions.transferId] == null) {
        "The $label transaction is now part of a transfer. Remove the transfer before undoing the trade."
    }
    return id
}

/** Deletes an undone trade's register row with everything on it (FK on), and any note that it was deleted before. */
private fun forgetCashRow(id: Int?, accountId: Int) {
    if (id == null) return
    // The file may bring the undone trade back.
    DeletedTradeRows.deleteWhere { (DeletedTradeRows.accountId eq accountId) and (DeletedTradeRows.transactionId eq id) }
    TransactionTags.deleteWhere { TransactionTags.transactionId eq id }
    SplitItems.deleteWhere { SplitItems.transactionId eq id }
    deleteTransactionAttachments(id.toLong())
    Transactions.deleteWhere { Transactions.id eq id }
}

/** The lots that already gave a return-of-capital gain, so their cost of $0 is what is left of a known one. */
internal fun returnOfCapitalLots(accountId: Int): Set<Int> = OtherGains.select(OtherGains.sourceId)
    .where { (OtherGains.accountId eq accountId) and (OtherGains.kind eq OtherGainKind.RETOFCAP.name) }
    .map { it[OtherGains.sourceId] }.toSet()

/**
 * Records the part of each lot's share of a return of capital above its cost, before the cut, as a
 * gain: [overCost] pairs the lots with their share. Replaces what [importIds] recorded before, when a
 * deleted holding is built again from its files.
 */
internal fun recordReturnOfCapitalGains(
    accountId: Int, symbol: String, overCost: List<Pair<ResultRow, Long>>, date: Long, importId: String, importIds: List<String>, cashId: Int
) {
    OtherGains.deleteWhere {
        (OtherGains.accountId eq accountId) and (OtherGains.kind eq OtherGainKind.RETOFCAP.name) and (OtherGains.importId inList importIds)
    }
    val now = Clock.System.now().toEpochMilliseconds()
    val ids = overCost.map { (lot, cut) ->
        OtherGains.insertAndGetId {
            it[OtherGains.accountId] = accountId
            it[OtherGains.symbol] = symbol
            it[kind] = OtherGainKind.RETOFCAP.name
            it[startDate] = lot[HoldingLots.acquiredDate]
            it[gainDate] = date
            it[shares] = lot[HoldingLots.shares]
            it[proceeds] = cut - lot[HoldingLots.costBasis]
            it[costBasis] = 0L
            it[sourceId] = lot[HoldingLots.id].value
            it[dateUnknown] = lot[HoldingLots.dateUnknown]
            it[noForm1099B] = true // a broker reports a sale there, and nothing was sold
            it[OtherGains.importId] = importId
            it[cashTransactionId] = cashId
            it[recordedAt] = now
        }.value
    }
    if (ids.isNotEmpty()) OtherGains.update({ OtherGains.id inList ids }) { it[groupId] = ids.first() }
}

/** The real purchase date of lot [lotId] is now known: gains from it take it, except one from before that date. Returns how many. */
internal fun datedReturnOfCapitalGains(lotId: Int, acquired: Long): Int = OtherGains.update({
    (OtherGains.kind eq OtherGainKind.RETOFCAP.name) and (OtherGains.sourceId eq lotId) and
        (OtherGains.dateUnknown eq true) and (OtherGains.gainDate greaterEq acquired)
}) {
    it[startDate] = acquired
    it[dateUnknown] = false
}

/** Deletes every short sale and other gain of an account that is going. */
internal fun deleteShortTradesOf(accountId: Int) {
    val shorts = ShortSales.select(ShortSales.id).where { ShortSales.accountId eq accountId }.map { it[ShortSales.id].value }
    HoldingSnapshots.deleteWhere { HoldingSnapshots.shortSaleId inList shorts }
    OtherGains.deleteWhere { OtherGains.accountId eq accountId }
    ShortSales.deleteWhere { ShortSales.accountId eq accountId }
}

internal fun ResultRow.toShortSale() = ShortSale(
    id = this[ShortSales.id].value.toLong(),
    accountId = this[ShortSales.accountId].value.toLong(),
    symbol = this[ShortSales.symbol],
    name = this[ShortSales.name],
    openedDate = this[ShortSales.openedDate],
    shares = this[ShortSales.shares],
    proceeds = this[ShortSales.proceeds],
    soldShares = this[ShortSales.soldShares],
    soldProceeds = this[ShortSales.soldProceeds]
)

internal fun ResultRow.toOtherGain(taxAdvantagedAccounts: Set<Long> = emptySet()) = OtherGain(
    id = this[OtherGains.id].value.toLong(),
    accountId = this[OtherGains.accountId].value.toLong(),
    symbol = this[OtherGains.symbol],
    kind = OtherGainKind.valueOf(this[OtherGains.kind]),
    startDate = this[OtherGains.startDate],
    gainDate = this[OtherGains.gainDate],
    shares = this[OtherGains.shares],
    proceeds = this[OtherGains.proceeds],
    costBasis = this[OtherGains.costBasis],
    sourceId = this[OtherGains.sourceId].toLong(),
    groupId = this[OtherGains.groupId]?.toLong(),
    covered = this[OtherGains.covered],
    noForm1099B = this[OtherGains.noForm1099B],
    dateUnknown = this[OtherGains.dateUnknown],
    taxAdvantaged = this[OtherGains.accountId].value.toLong() in taxAdvantagedAccounts
)

private fun shareText(shares: Double): String =
    java.math.BigDecimal(shares).setScale(8, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
