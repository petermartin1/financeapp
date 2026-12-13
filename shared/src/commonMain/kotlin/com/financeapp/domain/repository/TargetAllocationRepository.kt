package com.financeapp.domain.repository

import com.financeapp.domain.investments.AssetClass
import com.financeapp.domain.investments.TargetMode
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

    /** Whether targets are per symbol or per asset class; SYMBOL until changed (TODO 3.8). */
    fun observeTargetMode(): Flow<TargetMode>

    suspend fun setTargetMode(mode: TargetMode)

    /** Every stored asset-class target in basis points; emits again after each change (TODO 3.8). */
    fun observeClassTargets(): Flow<Map<AssetClass, Int>>

    /** Sets [assetClass]'s target to [basisPoints], 0..10000; null removes it. */
    suspend fun setClassTarget(assetClass: AssetClass, basisPoints: Int?)

    /** The asset class stored per symbol; a symbol not in the map counts as [AssetClass.DEFAULT] (TODO 3.8). */
    fun observeAssetClasses(): Flow<Map<String, AssetClass>>

    /** Sets [symbol]'s (upper-cased) asset class; null removes it, so it counts as the default again. */
    suspend fun setAssetClass(symbol: String, assetClass: AssetClass?)
}
