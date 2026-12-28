package com.financeapp.data.repository

import com.financeapp.db.schema.IdenticalSymbols
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

// The symbols the user treats as substantially identical for wash sales (TODO 3.6). Call these inside a transaction.

/** Every group, in the order declared, its symbols in alphabetical order. */
internal fun readIdenticalSymbolGroups(): List<List<String>> =
    IdenticalSymbols.selectAll()
        .orderBy(IdenticalSymbols.groupId to SortOrder.ASC, IdenticalSymbols.symbol to SortOrder.ASC)
        .groupBy({ it[IdenticalSymbols.groupId] }, { it[IdenticalSymbols.symbol] })
        .values.toList()

/** Stores [symbols] as one group; see [com.financeapp.domain.repository.InvestmentRepository.addIdenticalSymbolGroup]. */
internal fun writeIdenticalSymbolGroup(symbols: Collection<String>) {
    val group = symbols.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
    require(group.size >= 2) { "Pick at least two symbols to treat as identical." }
    val existing = readIdenticalSymbolGroups()
    for (symbol in group) {
        val taken = existing.firstOrNull { symbol in it } ?: continue
        throw IllegalArgumentException("$symbol is already in a group with ${(taken - symbol).joinToString(", ")}. Remove that group first.")
    }
    val newest = IdenticalSymbols.groupId.max()
    val id = (IdenticalSymbols.select(newest).single()[newest] ?: 0) + 1
    for (symbol in group) IdenticalSymbols.insert {
        it[IdenticalSymbols.groupId] = id
        it[IdenticalSymbols.symbol] = symbol
    }
}

/** Deletes the whole group [symbol] is in, if any. */
internal fun deleteIdenticalSymbolGroup(symbol: String) {
    val id = IdenticalSymbols.selectAll().where { IdenticalSymbols.symbol eq symbol.trim().uppercase() }
        .singleOrNull()?.get(IdenticalSymbols.groupId) ?: return
    IdenticalSymbols.deleteWhere { IdenticalSymbols.groupId eq id }
}
