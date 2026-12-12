package com.financeapp.domain.repository

import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.SecurityPrice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface InvestmentRepository {
    fun getPortfolio(): Flow<List<HoldingWithPrice>>
    fun getHoldingsByAccount(accountId: Long): Flow<List<Holding>>
    suspend fun getHoldingById(id: Long): Holding?
    suspend fun getAllHoldings(): List<Holding>
    suspend fun insertHolding(holding: Holding): Long

    /**
     * Records a purchase: adds it as a lot to the account's existing holding of [symbol] (symbols are
     * upper-cased), or creates the holding first. Atomic. Returns the holding id.
     *
     * When [paidFromCash], the same DB transaction also debits the account's cash by [costBasis]
     * (a "Buy SYMBOL" transaction), so funding the account and buying don't count the money twice
     * in net worth. Leave it off to enter a position already held (TODO 0.4).
     */
    suspend fun addHoldingPurchase(
        accountId: Long,
        symbol: String,
        name: String?,
        shares: Double,
        costBasis: Long,
        acquiredDate: Long,
        purpose: String?,
        notes: String?,
        paidFromCash: Boolean = false
    ): Long
    /** Saves the holding's symbol and name only; shares and cost basis come from its lots. */
    suspend fun updateHolding(holding: Holding)
    suspend fun deleteHolding(id: Long)
    fun getLots(holdingId: Long): Flow<List<HoldingLot>>
    /** Adds a lot; when [paidFromCash], also debits the holding's account cash by its cost (see [addHoldingPurchase]). */
    suspend fun insertHoldingLot(lot: HoldingLot, paidFromCash: Boolean = false): Long
    suspend fun updateHoldingLot(lot: HoldingLot)
    suspend fun deleteHoldingLot(id: Long)
    suspend fun getLatestPrice(symbol: String): SecurityPrice?
    /**
     * Stores [price] as the symbol's price for [date]'s local day. [previousClose] is the prior
     * session's close from the quote source; null (a manual price) keeps any already stored for that day.
     */
    suspend fun updatePrice(symbol: String, price: Long, date: Long, previousClose: Long? = null)
    suspend fun getPriceHistory(symbol: String, limit: Int): List<SecurityPrice>

    /**
     * Emits once on collection and again whenever holdings, lots or prices change, so screens
     * showing derived figures (performance, totals) can reload.
     */
    fun observeChanges(): Flow<Unit> = getPortfolio().map { }

    // Notification methods for reactive updates
    fun notifyHoldingsChanged()
    fun notifyPricesChanged()
}
