package com.financeapp.domain.repository

import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentImportResult
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.Positions
import com.financeapp.domain.model.SecurityPrice
import com.financeapp.domain.model.ShortPosition
import com.financeapp.domain.model.ShortTrades
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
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
    /** Saves the lot's date, shares, cost, purpose and notes; [HoldingLot.covered] is changed only by [setLotCovered]. */
    suspend fun updateHoldingLot(lot: HoldingLot)
    suspend fun deleteHoldingLot(id: Long)

    /**
     * Records a sale of [shares] of the holding for [proceeds] cents (net of fees) on [saleDate].
     * Shares come from the lots bought on or before [saleDate], oldest first (FIFO), or only from
     * [lotId] when given. Each lot drawn on yields a [LotSale] with its share of the cost and
     * proceeds; used-up lots are removed and the rest reduced. Atomic: on failure (more shares than
     * were held, a lot bought after the sale) nothing changes and [IllegalArgumentException] is thrown.
     *
     * When [depositToCash], the same DB transaction credits the account's cash with the proceeds
     * (a "Sell SYMBOL" transaction), mirroring the Buy debit of [addHoldingPurchase] (TODO 3.1).
     */
    suspend fun sellShares(
        holdingId: Long,
        shares: Double,
        proceeds: Long,
        saleDate: Long,
        lotId: Long? = null,
        depositToCash: Boolean = false
    ): List<LotSale>
    /**
     * Undoes the sale [saleId] belongs to, every lot row of it (TODO 3.5), in one DB transaction:
     * the shares and cost go back to the lots they came from (a used-up lot is re-created with its
     * date, purpose and notes; a deleted holding is re-created), the [LotSale] rows are deleted, and
     * so is the "Sell SYMBOL" cash credit written with it. A sale recorded before undo support has
     * no link to its credit, so its cash is left alone. Throws [IllegalArgumentException], having
     * changed nothing, when the sale is gone or its credit has been reconciled or made a transfer.
     */
    suspend fun undoSale(saleId: Long): Unit =
        throw UnsupportedOperationException("Undoing a sale is not supported here")
    /** Sales recorded for the holding's account and symbol, newest first; re-emits after a sale. */
    fun getSales(holdingId: Long): Flow<List<LotSale>>
    /**
     * Applies brokerage statement rows to [accountId] in one DB transaction (TODO 3.3), in date
     * order with a day's sales after its buys: buys add lots and debit the cash, sales draw lots
     * down FIFO and credit the proceeds, income credits the cash (dividends also go on the
     * holding's dividend list), reinvestments do both, and cash rows are stored as they are. Each
     * row's FITID is kept as the cash row's import id, so rows already imported are skipped.
     */
    suspend fun importInvestmentTransactions(
        accountId: Long,
        rows: List<ImportedInvestmentTransaction>
    ): InvestmentImportResult
    /** Every recorded sale, oldest first (for the realized-gains report). */
    suspend fun getAllSales(): List<LotSale>
    /** Every lot still held, with its holding's account and symbol (for wash-sale matching, TODO 3.6). */
    suspend fun getAllHeldLots(): List<HeldLot> = emptyList()
    /** Open short sales by account and symbol, with current prices (TODO 3.7). */
    fun getShortPositions(): Flow<List<ShortPosition>> = flowOf(emptyList())
    /** The holdings and what is owed on short sales: everything net worth and totals must count. */
    fun getPositions(): Flow<Positions> = combine(getPortfolio(), getShortPositions(), ::Positions)
    /** Every recorded short sale and cover, newest first (TODO 3.7). */
    suspend fun getShortTrades(): ShortTrades = ShortTrades()
    /** Realized gains that aren't lot sales, oldest first: covers and returns of capital above cost (TODO 3.7). */
    suspend fun getOtherGains(): List<OtherGain> = emptyList()
    /**
     * Undoes a short sale and its cash row. Throws [IllegalArgumentException], having changed nothing,
     * when some of it has been covered or its cash row is reconciled, moved or a transfer.
     */
    suspend fun undoShortSale(shortSaleId: Long): Unit =
        throw UnsupportedOperationException("Undoing a short sale is not supported here")
    /**
     * Undoes the cover [gainId] belongs to: the shares are owed again, in today's shares, and its cash
     * row goes. Refused like [undoShortSale], and while a later cover of the symbol is recorded,
     * since covers go to the oldest short sale first.
     */
    suspend fun undoShortCover(gainId: Long): Unit =
        throw UnsupportedOperationException("Undoing a cover is not supported here")
    /** Each holding's wash-sale basis adjustment in cents, by holding id; holdings with none are left out (TODO 3.6). */
    suspend fun getHoldingWashAdjustments(): Map<Long, Long> =
        com.financeapp.domain.reporting.holdingWashAdjustments(getAllSales(), getAllHeldLots())
    /**
     * Marks the lot [lotId] as having its basis reported to the IRS or not (TODO 3.6). Sales recorded
     * from it afterwards start with the lot's value; sales already recorded keep theirs.
     */
    suspend fun setLotCovered(lotId: Long, covered: Boolean): Unit =
        throw UnsupportedOperationException("Marking a lot's basis as reported is not supported here")
    /**
     * Marks the sale row [saleId] as having its basis reported to the IRS (Form 8949 box A/D) or not
     * (TODO 3.6). Marking it clears [setSaleNoForm1099B], since the form is where basis is reported.
     * An [OtherGain] is given as its id negated, as in the capital-gains report.
     */
    suspend fun setSaleCovered(saleId: Long, covered: Boolean): Unit =
        throw UnsupportedOperationException("Changing a sale's Form 8949 box is not supported here")
    /** Marks the sale row [saleId] as having no Form 1099-B (Form 8949 box C/F) or not; marking it clears [setSaleCovered] (TODO 3.6). */
    suspend fun setSaleNoForm1099B(saleId: Long, none: Boolean): Unit =
        throw UnsupportedOperationException("Changing a sale's Form 8949 box is not supported here")
    /** The groups of symbols the user treats as substantially identical for wash sales, in the order declared (TODO 3.6). */
    suspend fun getIdenticalSymbolGroups(): List<List<String>> = emptyList()
    /**
     * Declares [symbols] substantially identical to each other for wash sales, in every account and
     * year (TODO 3.6). Throws [IllegalArgumentException], having changed nothing, for fewer than two
     * symbols or one that is already in a group.
     */
    suspend fun addIdenticalSymbolGroup(symbols: Collection<String>): Unit =
        throw UnsupportedOperationException("Substantially identical symbols are not supported here")
    /** Removes the whole group [symbol] is in, if any (TODO 3.6). */
    suspend fun removeIdenticalSymbolGroup(symbol: String): Unit =
        throw UnsupportedOperationException("Substantially identical symbols are not supported here")
    suspend fun getLatestPrice(symbol: String): SecurityPrice?
    /**
     * Stores [price] as the symbol's price for [date]'s local day. [previousClose] is the prior
     * session's close from the quote source; null (a manual price) keeps any already stored for that day.
     */
    suspend fun updatePrice(symbol: String, price: Long, date: Long, previousClose: Long? = null)
    suspend fun getPriceHistory(symbol: String, limit: Int): List<SecurityPrice>

    /**
     * Stores a price typed in by hand (as [updatePrice] does) and marks [symbol] manually priced in
     * the same DB transaction, so automatic quotes leave it alone until [clearManualPrice] (TODO 0.44a).
     */
    suspend fun setManualPrice(symbol: String, price: Long, date: Long): Unit =
        throw UnsupportedOperationException("Manual prices are not supported here")

    /**
     * Stores a fetched quote as [updatePrice] does, unless [symbol] is manually priced; the check and
     * the write share one DB transaction, so a price typed in while a quote was in flight wins.
     * Returns whether the quote was stored. Every automatic price source must write through this.
     */
    suspend fun updateQuotedPrice(symbol: String, price: Long, date: Long, previousClose: Long?): Boolean {
        if (symbol in getManuallyPricedSymbols()) return false
        updatePrice(symbol, price, date, previousClose)
        return true
    }

    /** Symbols whose price was set by hand and that automatic quote refreshes skip (TODO 0.44a). */
    suspend fun getManuallyPricedSymbols(): Set<String> = emptySet()

    /** Lets automatic quotes update [symbol] again ("Use quotes again"); the stored price is kept. */
    suspend fun clearManualPrice(symbol: String): Unit =
        throw UnsupportedOperationException("Manual prices are not supported here")

    /**
     * Emits once on collection and again whenever holdings, lots or prices change, so screens
     * showing derived figures (performance, totals) can reload.
     */
    fun observeChanges(): Flow<Unit> = getPortfolio().map { }

    // Notification methods for reactive updates
    fun notifyHoldingsChanged()
    fun notifyPricesChanged()
}
