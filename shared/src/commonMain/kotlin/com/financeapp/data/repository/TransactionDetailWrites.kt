package com.financeapp.data.repository

import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionAttachments
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.SplitItem
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*

/*
 * Tag and split writes shared by TagRepositoryImpl and TransactionRepositoryImpl. They must be
 * called inside an open Exposed transaction, so a transaction edit can write its row, tags and
 * splits all-or-nothing (TODO 0.32).
 */

/** Removes the transaction's attachments; every transaction delete path calls this first (FK on, TODO 5.5). */
internal fun deleteTransactionAttachments(transactionId: Long) {
    TransactionAttachments.deleteWhere { TransactionAttachments.transactionId eq transactionId.toInt() }
}

/** Replaces the transaction's tags with [tagIds]. */
internal fun writeTransactionTags(transactionId: Long, tagIds: List<Long>) {
    TransactionTags.deleteWhere { TransactionTags.transactionId eq transactionId.toInt() }
    tagIds.forEach { tagId ->
        TransactionTags.insert {
            it[TransactionTags.transactionId] = transactionId.toInt()
            it[TransactionTags.tagId] = tagId.toInt()
        }
    }
}

/**
 * Replaces the transaction's split lines with [splits]. An empty list clears the split.
 * Splits must account for the whole transaction: their amounts have to sum to the parent
 * amount, otherwise the books don't balance (R5).
 */
internal fun writeTransactionSplits(transactionId: Long, splits: List<SplitItem>) {
    if (splits.isNotEmpty()) {
        val parentAmount = Transactions
            .selectAll().where { Transactions.id eq transactionId.toInt() }
            .singleOrNull()
            ?.get(Transactions.amount)
            ?: throw IllegalArgumentException("Cannot set splits: transaction $transactionId not found")

        val splitSum = splits.sumOf { it.amount }
        require(splitSum == parentAmount) {
            "Split amounts must sum to the transaction amount ($parentAmount cents) but summed to $splitSum cents"
        }
    }

    SplitItems.deleteWhere { SplitItems.transactionId eq transactionId.toInt() }
    splits.forEach { split ->
        SplitItems.insert {
            it[SplitItems.transactionId] = transactionId.toInt()
            it[SplitItems.categoryId] = split.categoryId?.toInt()
            it[SplitItems.amount] = split.amount
            it[SplitItems.memo] = split.memo
        }
    }
}
