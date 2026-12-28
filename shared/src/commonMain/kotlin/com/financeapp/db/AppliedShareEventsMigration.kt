package com.financeapp.db

import com.financeapp.db.schema.AppliedShareEvents
import com.financeapp.db.schema.SchemaMigrations
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.parseSplitRatio
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Clock

/**
 * One-time migration (TODO 7.13): records the splits, returns of capital and share transfers out
 * already applied in [AppliedShareEvents], read from their register rows. A row whose memo the user
 * changed can't be read and is left out, as it already was before. Recorded in [SchemaMigrations].
 */
object AppliedShareEventsMigration {
    const val NAME = "2026-12-applied-share-events"

    /** Returns true if it ran now, false if this database had it already. */
    fun run(database: Database): Boolean = transaction(database) {
        if (SchemaMigrations.selectAll().where { SchemaMigrations.name eq NAME }.any()) return@transaction false

        Transactions.selectAll().where { Transactions.transactionType inList SHARE_EVENT_TYPES }
            .orderBy(Transactions.id).toList().forEach { row ->
                val type = row[Transactions.transactionType]!!
                val memo = row[Transactions.memo]
                val symbol = tradeMemoSymbol(type, memo) ?: return@forEach
                AppliedShareEvents.insert {
                    it[accountId] = row[Transactions.accountId]
                    it[AppliedShareEvents.symbol] = symbol
                    it[kind] = type
                    it[ratio] = if (type == "SPLIT") parseSplitRatio(memo!!.substringAfterLast(' ')) else null
                    it[date] = row[Transactions.date]
                    it[recordedAt] = row[Transactions.createdAt]
                    it[transactionId] = row[Transactions.id].value
                }
            }

        SchemaMigrations.insert {
            it[name] = NAME
            it[appliedAt] = Clock.System.now().toEpochMilliseconds()
        }
        true
    }
}

private val SHARE_EVENT_TYPES = listOf("SPLIT", "RETOFCAP", "SHRSOUT")

/** The memos an imported or recorded trade's row is given, before the symbol. */
private val TRADE_MEMOS = mapOf(
    "BUY" to listOf("Buy "), "SELL" to listOf("Sell ", "Cash in lieu "), "SPLIT" to listOf("Split "),
    "SHORT" to listOf("Sell short "), "COVER" to listOf("Buy to cover "),
    "RETOFCAP" to listOf("Return of capital "), "SHRSIN" to listOf("Shares in "), "SHRSOUT" to listOf("Shares out ")
)

/** The symbol in a trade row's own [memo] ("Split AAPL 2-for-1" is AAPL); null when the memo has been changed. */
internal fun tradeMemoSymbol(type: String?, memo: String?): String? {
    val prefix = TRADE_MEMOS[type]?.firstOrNull { memo?.startsWith(it) == true } ?: return null
    val rest = memo!!.removePrefix(prefix)
    if (type != "SPLIT") return rest.ifBlank { null }
    return rest.substringBeforeLast(' ', "").takeIf { it.isNotBlank() && parseSplitRatio(rest.substringAfterLast(' ')) != null }
}
