package com.financeapp.domain.repository

import kotlinx.coroutines.flow.Flow

/** Target portfolio share per symbol, in basis points (60% = 6000), for rebalancing (TODO 3.4). */
interface TargetAllocationRepository {
    /** Every stored target by symbol; emits on collection and again after each change. */
    fun observeTargets(): Flow<Map<String, Int>>

    /** Sets [symbol]'s target (upper-cased) to [basisPoints], 0..10000; null removes it. */
    suspend fun setTarget(symbol: String, basisPoints: Int?)

    /** Trades smaller than this many cents are held (0 = no minimum); emits again after a change (TODO 3.8). */
    fun observeMinTradeCents(): Flow<Long>

    /** Sets the minimum trade; 0 removes it. Negative amounts are rejected. */
    suspend fun setMinTradeCents(cents: Long)
}
