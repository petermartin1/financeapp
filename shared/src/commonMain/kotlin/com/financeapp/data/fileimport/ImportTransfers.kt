package com.financeapp.data.fileimport

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.ui.scheduled.MATCH_WINDOW_DAYS
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.math.abs

/*
 * QIF transfers (TODO 0.13). A QIF line whose category is "[Account Name]" (L, or a split line's S)
 * moves money to or from another account. On import it becomes a linked transfer, the way the app
 * models every transfer: both legs uncategorized, each pointing at the other through transferId,
 * so it never counts as income or expense.
 */

/**
 * The account named by a QIF transfer category such as "[Savings]" or "[Savings]/Class", trimmed;
 * null when [categoryPath] isn't a transfer or names no account.
 */
fun transferAccountName(categoryPath: String?): String? {
    val raw = categoryPath?.trim().orEmpty()
    if (!raw.startsWith("[")) return null
    return raw.removePrefix("[").substringBefore(']').trim().ifEmpty { null }
}

/** Why some transfers in a file couldn't be linked to the account they name. */
enum class UnlinkedTransferReason {
    /** No account has that name. */
    UNKNOWN_ACCOUNT,
    /** More than one account has that name, so the right one can't be told. */
    AMBIGUOUS_ACCOUNT,
    /** It names the account the file is being imported into. */
    SAME_ACCOUNT,
    /** That account is kept in another currency; the app doesn't convert (TODO 5.2). */
    DIFFERENT_CURRENCY
}

/** [count] transfers naming [accountName] (as the file wrote it) were left uncategorized for [reason]. */
data class UnlinkedTransfers(val accountName: String, val count: Int, val reason: UnlinkedTransferReason)

/** An account as transfer matching needs it. */
internal data class TransferAccount(val id: Long, val name: String, val currency: String)

/**
 * Finds the account a transfer names: by name, case-insensitively and ignoring surrounding spaces.
 * The account being imported into ([importAccountId]) can't be the other side.
 */
internal class TransferAccountDirectory(accounts: List<TransferAccount>, private val importAccountId: Long) {
    private val byName = accounts.groupBy { it.name.trim().lowercase() }
    private val importCurrency = accounts.firstOrNull { it.id == importAccountId }?.currency?.trim()?.uppercase()

    sealed interface Lookup {
        data class Found(val accountId: Long) : Lookup
        data class NotLinked(val reason: UnlinkedTransferReason) : Lookup
    }

    fun lookup(name: String): Lookup {
        val matches = byName[name.trim().lowercase()].orEmpty()
        val account = when {
            matches.isEmpty() -> return Lookup.NotLinked(UnlinkedTransferReason.UNKNOWN_ACCOUNT)
            matches.size > 1 -> return Lookup.NotLinked(UnlinkedTransferReason.AMBIGUOUS_ACCOUNT)
            else -> matches.single()
        }
        if (account.id == importAccountId) return Lookup.NotLinked(UnlinkedTransferReason.SAME_ACCOUNT)
        if (importCurrency != null && account.currency.trim().uppercase() != importCurrency) {
            return Lookup.NotLinked(UnlinkedTransferReason.DIFFERENT_CURRENCY)
        }
        return Lookup.Found(account.id)
    }
}

/**
 * One row to write: [row] came from the file's record number [origin]; [transferTo] is the other
 * account when the row is a transfer to link.
 */
internal data class PlannedRow(val origin: Int, val row: ImportedTransaction, val transferTo: Long?)

internal data class TransferPlan(val rows: List<PlannedRow>, val unlinked: List<UnlinkedTransfers>)

/** Suffix of the import id given to a transfer split line written as its own row. */
internal const val SPLIT_TRANSFER_SUFFIX = "#xfer"

/**
 * Turns the file's records into the rows to write:
 * - an unsplit record whose category (or lone split line) names a known account is a transfer row,
 * - each split line naming a known account becomes its own transfer row (the app links transfers
 *   per transaction, not per split line); the rest of the record keeps its other split lines. The
 *   record's rows still add up to its amount. The first row keeps the record's import id, the
 *   others get a derived one, so a re-import is a duplicate,
 * - transfers naming an account that can't be linked stay as they were (uncategorized) and are
 *   counted in [TransferPlan.unlinked].
 */
internal fun planTransferRows(records: List<ImportedTransaction>, accounts: TransferAccountDirectory): TransferPlan {
    val rows = mutableListOf<PlannedRow>()
    val unlinked = LinkedHashMap<Pair<String, UnlinkedTransferReason>, UnlinkedTransfers>()
    fun linkable(name: String): Long? = when (val found = accounts.lookup(name)) {
        is TransferAccountDirectory.Lookup.Found -> found.accountId
        is TransferAccountDirectory.Lookup.NotLinked -> {
            val key = name.lowercase() to found.reason
            val seen = unlinked[key]
            unlinked[key] = seen?.copy(count = seen.count + 1) ?: UnlinkedTransfers(name, 1, found.reason)
            null
        }
    }
    val shape = ImportCategoryResolver(emptyList())

    for ((origin, record) in records.withIndex()) {
        val isSplit = shape.splits(record.amount, record.splits).isNotEmpty()
        if (!isSplit) {
            val name = transferAccountName(record.category)
                ?: transferAccountName(record.splits.singleOrNull()?.categoryPath)
            rows += PlannedRow(origin, record, name?.let(::linkable))
            continue
        }
        val transferLines = mutableListOf<Pair<ImportedSplit, Long>>()
        val otherLines = mutableListOf<ImportedSplit>()
        for (line in record.splits) {
            val target = transferAccountName(line.categoryPath)?.let(::linkable)
            if (target != null) transferLines += line to target else otherLines += line
        }
        if (transferLines.isEmpty()) {
            rows += PlannedRow(origin, record, null)
            continue
        }
        val produced = mutableListOf<PlannedRow>()
        val remainder = record.amount - transferLines.sumOf { it.first.amount }
        if (otherLines.isNotEmpty() || remainder != 0L) {
            // The record's own category is set aside: its remaining split lines say what it is.
            produced += PlannedRow(origin, record.copy(amount = remainder, splits = otherLines, category = null), null)
        }
        for ((line, target) in transferLines) {
            produced += PlannedRow(
                origin,
                record.copy(amount = line.amount, splits = emptyList(), category = line.categoryPath, memo = line.memo ?: record.memo),
                target
            )
        }
        produced.forEachIndexed { i, planned ->
            val fitId = if (i == 0) record.fitId else "${record.fitId}$SPLIT_TRANSFER_SUFFIX$i"
            rows += planned.copy(row = planned.row.copy(fitId = fitId))
        }
    }
    return TransferPlan(rows, unlinked.values.toList())
}

/** One possible pairing of an import row with an existing entry, [days] apart. */
internal data class PairCandidate(val rowIndex: Int, val entryId: Long, val days: Long)

/** Pairs rows with entries closest dates first (then oldest entry); each row and entry pairs at most once. */
internal fun pairClosest(candidates: List<PairCandidate>): Map<Int, Long> {
    val pairs = LinkedHashMap<Int, Long>()
    val claimed = mutableSetOf<Long>()
    for (c in candidates.sortedWith(compareBy({ it.days }, { it.entryId }, { it.rowIndex }))) {
        if (c.rowIndex in pairs || c.entryId in claimed) continue
        pairs[c.rowIndex] = c.entryId
        claimed += c.entryId
    }
    return pairs
}

private fun plural(count: Int) = if (count == 1) "$count transfer" else "$count transfers"

/** Plain-language lines for the import summary about [unlinked] transfers. */
internal fun unlinkedTransferNotes(unlinked: List<UnlinkedTransfers>): List<String> = unlinked.map { u ->
    when (u.reason) {
        UnlinkedTransferReason.UNKNOWN_ACCOUNT -> "${plural(u.count)} to unknown account '${u.accountName}' left uncategorized"
        UnlinkedTransferReason.AMBIGUOUS_ACCOUNT ->
            "${plural(u.count)} to '${u.accountName}' left uncategorized: more than one account has that name"
        UnlinkedTransferReason.SAME_ACCOUNT ->
            "${plural(u.count)} to '${u.accountName}' left uncategorized: it names the account being imported into"
        UnlinkedTransferReason.DIFFERENT_CURRENCY ->
            "${plural(u.count)} to '${u.accountName}' left uncategorized: that account is in another currency"
    }
}


/** True when [this] could be a transfer: its category or a split line names an account in brackets. */
internal val ImportedTransaction.mayBeTransfer: Boolean
    get() = transferAccountName(category) != null || splits.any { transferAccountName(it.categoryPath) != null }

/** Every account, for finding the one a transfer names. Call inside a DB transaction. */
internal fun loadTransferAccounts(): List<TransferAccount> =
    Accounts.selectAll().map {
        TransferAccount(it[Accounts.id].value.toLong(), it[Accounts.name], it[Accounts.currency])
    }

/** A transfer row just inserted as [txnId], still to be linked to [transferTo]. */
internal data class InsertedTransfer(val txnId: Long, val row: ImportedTransaction, val transferTo: Long, val payeeId: Long?)

private fun LocalDate.daysTo(other: LocalDate): Long = abs(other.toEpochDays().toLong() - toEpochDays().toLong())

/**
 * Transfer rows of [planned] that are already recorded in [accountId]: a transfer side with no
 * import id yet (created by the other account's import, or entered by hand) that is linked to the
 * account the row names, with the same amount, dated within [MATCH_WINDOW_DAYS] days. Closest
 * dates pair first. Each such side takes its row's import id, so the row isn't written again and
 * a re-import is a duplicate. Rows in [taken] are already matched to another entry and claim nothing
 * (TODO 7.15). Returns row index -> claimed side. Call inside a DB transaction.
 */
internal fun claimRecordedTransferSides(accountId: Long, planned: List<PlannedRow>, taken: Set<Int>, nowMillis: Long): Map<Int, Long> {
    val transferRows = planned.withIndex().filter { it.value.transferTo != null && it.index !in taken }
    if (transferRows.isEmpty()) return emptyMap()
    data class Side(val id: Long, val amount: Long, val date: LocalDate, val counterpartId: Long)
    val sides = Transactions.selectAll().where {
        (Transactions.accountId eq accountId.toInt()) and Transactions.transferId.isNotNull() and
            Transactions.importId.isNull() and (Transactions.amount inList transferRows.map { it.value.row.amount }.distinct())
    }.map {
        Side(it[Transactions.id].value.toLong(), it[Transactions.amount], it[Transactions.date].toCalendarDate(),
            it[Transactions.transferId]!!.value.toLong())
    }
    if (sides.isEmpty()) return emptyMap()
    val counterpartAccount = sides.map { it.counterpartId.toInt() }.distinct().chunked(1000).flatMap { chunk ->
        Transactions.select(Transactions.id, Transactions.accountId).where { Transactions.id inList chunk }
            .map { it[Transactions.id].value.toLong() to it[Transactions.accountId].value.toLong() }
    }.toMap()

    val candidates = transferRows.flatMap { (index, plannedRow) ->
        sides.filter { side ->
            side.amount == plannedRow.row.amount && counterpartAccount[side.counterpartId] == plannedRow.transferTo &&
                side.date.daysTo(plannedRow.row.date) <= MATCH_WINDOW_DAYS
        }.map { PairCandidate(index, it.id, it.date.daysTo(plannedRow.row.date)) }
    }
    val claims = pairClosest(candidates)
    for ((index, sideId) in claims) {
        Transactions.update({ Transactions.id eq sideId.toInt() }) {
            it[Transactions.importId] = planned[index].row.fitId
            if (planned[index].row.isCleared) it[Transactions.isCleared] = true
            if (planned[index].row.isReconciled) it[Transactions.isReconciled] = true
            it[Transactions.updatedAt] = nowMillis
        }
    }
    return claims
}

/**
 * Types of the rows a brokerage account's trades and income write. They belong to their trade, so
 * they are never the other side of a transfer; cash moved in or out of the account ("CASH") can be.
 */
private val TRADE_ROW_TYPES = setOf("BUY", "SELL", "SHORT", "COVER", "INCOME", "SPLIT", "RETOFCAP", "SHRSIN", "SHRSOUT", "JOURNAL")

/**
 * Links each of [inserted] to an entry already in the account it names, when one is there: not
 * linked to anything, the opposite amount, dated within [MATCH_WINDOW_DAYS] days, not split, and
 * uncategorized or in a transfer-type category (an income or expense entry is the user saying it
 * isn't this transfer). A trade's cash row (see [TRADE_ROW_TYPES]) is never one. Closest dates pair first. The matched entry keeps its date and becomes
 * uncategorized like every transfer. Returns the ids of the rows linked. Call inside a DB transaction.
 */
internal fun linkTransfersToExistingEntries(inserted: List<InsertedTransfer>, nowMillis: Long): Set<Long> {
    if (inserted.isEmpty()) return emptySet()
    data class Entry(val id: Long, val accountId: Long, val amount: Long, val date: LocalDate, val categoryId: Long?)
    val entries = Transactions.selectAll().where {
        (Transactions.accountId inList inserted.map { it.transferTo.toInt() }.distinct()) and
            Transactions.transferId.isNull() and (Transactions.amount inList inserted.map { -it.row.amount }.distinct())
    }.filter { it[Transactions.transactionType] !in TRADE_ROW_TYPES }.map {
        Entry(it[Transactions.id].value.toLong(), it[Transactions.accountId].value.toLong(), it[Transactions.amount],
            it[Transactions.date].toCalendarDate(), it[Transactions.categoryId]?.value?.toLong())
    }
    if (entries.isEmpty()) return emptySet()
    val entryIds = entries.map { it.id.toInt() }
    val split = entryIds.chunked(1000).flatMap { chunk ->
        SplitItems.select(SplitItems.transactionId).where { SplitItems.transactionId inList chunk }
            .map { it[SplitItems.transactionId].value.toLong() }
    }.toSet()
    val transferCategories = Categories.select(Categories.id).where { Categories.type eq CategoryType.TRANSFER.name }
        .map { it[Categories.id].value.toLong() }.toSet()
    val eligible = entries.filter { it.id !in split && (it.categoryId == null || it.categoryId in transferCategories) }

    val candidates = inserted.withIndex().flatMap { (index, transfer) ->
        eligible.filter { entry ->
            entry.accountId == transfer.transferTo && entry.amount == -transfer.row.amount &&
                entry.date.daysTo(transfer.row.date) <= MATCH_WINDOW_DAYS
        }.map { PairCandidate(index, it.id, it.date.daysTo(transfer.row.date)) }
    }
    val pairs = pairClosest(candidates)
    for ((index, entryId) in pairs) {
        val txnId = inserted[index].txnId
        Transactions.update({ Transactions.id eq entryId.toInt() }) {
            it[Transactions.transferId] = txnId.toInt()
            it[Transactions.categoryId] = null
            it[Transactions.updatedAt] = nowMillis
        }
        Transactions.update({ Transactions.id eq txnId.toInt() }) { it[Transactions.transferId] = entryId.toInt() }
    }
    return pairs.keys.map { inserted[it].txnId }.toSet()
}

/**
 * Creates the other side of each of [transfers] in the account it names: the opposite amount on
 * the same date, same payee and memo, uncategorized, linked both ways, and with no import id so
 * that account's own file can claim it later (see [claimRecordedTransferSides]). Call inside a DB
 * transaction.
 */
internal fun createTransferSides(transfers: List<InsertedTransfer>, nowMillis: Long) {
    for (transfer in transfers) {
        val sideId = Transactions.insert {
            it[Transactions.accountId] = transfer.transferTo.toInt()
            it[Transactions.date] = transfer.row.date.toStoredMillis()
            it[Transactions.amount] = -transfer.row.amount
            it[Transactions.payeeId] = transfer.payeeId?.toInt()
            it[Transactions.categoryId] = null
            it[Transactions.memo] = transfer.row.memo
            it[Transactions.isCleared] = false
            it[Transactions.transferId] = transfer.txnId.toInt()
            it[Transactions.createdAt] = nowMillis
            it[Transactions.updatedAt] = nowMillis
        }[Transactions.id].value.toLong()
        Transactions.update({ Transactions.id eq transfer.txnId.toInt() }) { it[Transactions.transferId] = sideId.toInt() }
    }
}
