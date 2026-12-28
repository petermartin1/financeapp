package com.financeapp.data.repository

import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.db.LotDateUnknownMigration
import com.financeapp.data.fileimport.AmountParser
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.AppliedShareEvents
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.DeletedTradeRows
import com.financeapp.db.schema.DividendEvents
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.ManualPriceSymbols
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.SecurityPrices
import com.financeapp.db.schema.OtherGains
import com.financeapp.db.schema.ShortSales
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.model.InvestmentImportResult
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.OtherGainKind
import com.financeapp.domain.model.SecurityPrice
import com.financeapp.domain.model.ShortPosition
import com.financeapp.domain.model.ShortTrades
import com.financeapp.domain.model.formatSplitRatio
import com.financeapp.domain.reporting.heldLotWashAdjustments
import com.financeapp.domain.repository.InvestmentRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class InvestmentRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // Called after a purchase paid from the account's cash wrote a transaction, so registers and
    // balances refresh. Wired to the transaction/account repositories in Koin.
    private val onCashChanged: () -> Unit = {}
) : InvestmentRepository {

    // Triggers for reactive updates
    private val holdingsRefreshTrigger = MutableStateFlow(0L)
    private val pricesRefreshTrigger = MutableStateFlow(0L)
    private val lotsRefreshTrigger = MutableStateFlow(0L)
    private val salesRefreshTrigger = MutableStateFlow(0L)

    override fun notifyHoldingsChanged() {
        holdingsRefreshTrigger.value += 1
    }

    override fun notifyPricesChanged() {
        pricesRefreshTrigger.value += 1
    }

    private fun notifyLotsChanged() {
        lotsRefreshTrigger.value += 1
    }

    private fun notifySalesChanged() {
        salesRefreshTrigger.value += 1
    }

    // Lot edits always also bump the holdings trigger, so holdings + prices covers every change.
    override fun observeChanges(): Flow<Unit> =
        combine(holdingsRefreshTrigger, pricesRefreshTrigger) { _, _ -> Unit }

    override fun getPortfolio(): Flow<List<HoldingWithPrice>> =
        combine(holdingsRefreshTrigger, pricesRefreshTrigger) { _, _ -> Unit }
            .map { _ ->
                // Read before the portfolio query; it opens its own transactions (TODO 3.6).
                val wash = getHoldingWashAdjustments()
                withContext(ioDispatcher) {
                    transaction(database) {
                        val manual = manuallyPricedSymbols()
                        // Holdings with an unknown-date lot, and those with no lots at all: legacy
                        // shares that become an unknown-date lot when first opened (TODO 0.44b).
                        val withUnknownLot = HoldingLots.select(HoldingLots.holdingId)
                            .where { HoldingLots.dateUnknown eq true }
                            .map { it[HoldingLots.holdingId].value.toLong() }.toSet()
                        val withLots = HoldingLots.select(HoldingLots.holdingId).withDistinct()
                            .map { it[HoldingLots.holdingId].value.toLong() }.toSet()
                        // Join Holdings with Accounts (innerJoin since every holding must have an account)
                        Holdings
                            .innerJoin(Accounts, { accountId }, { Accounts.id })
                            .selectAll()
                            .map { row ->
                                val holding = row.toHoldingDomain()

                                // Get latest price for this symbol
                                val latestPrice = SecurityPrices
                                    .selectAll().where { SecurityPrices.symbol eq holding.symbol }
                                    .orderBy(SecurityPrices.date to SortOrder.DESC)
                                    .limit(1)
                                    .singleOrNull()
                                    ?.get(SecurityPrices.price)

                                HoldingWithPrice(
                                    holding = holding,
                                    currentPrice = latestPrice,
                                    accountName = row[Accounts.name],
                                    washSaleAdjustment = wash[holding.id] ?: 0L,
                                    isManualPrice = holding.symbol in manual,
                                    hasUnknownLotDate = holding.id in withUnknownLot ||
                                        (holding.id !in withLots && (holding.shares != 0.0 || holding.costBasis != 0L))
                                )
                            }
                    }
                }
            }

    override fun getHoldingsByAccount(accountId: Long): Flow<List<Holding>> =
        holdingsRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Holdings
                        .selectAll().where { Holdings.accountId eq accountId.toInt() }
                        .map { it.toHoldingDomain() }
                }
            }
        }

    override fun getLots(holdingId: Long): Flow<List<HoldingLot>> =
        lotsRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    ensureLotsExist(holdingId.toInt())
                    HoldingLots
                        .selectAll().where { HoldingLots.holdingId eq holdingId.toInt() }
                        .orderBy(HoldingLots.acquiredDate to SortOrder.ASC, HoldingLots.id to SortOrder.ASC)
                        .map { it.toLotDomain() }
                }
            }
        }

    override suspend fun getHoldingById(id: Long): Holding? = withContext(Dispatchers.IO) {
        transaction(database) {
            Holdings.selectAll().where { Holdings.id eq id.toInt() }
                .singleOrNull()
                ?.toHoldingDomain()
        }
    }

    override suspend fun getAllHoldings(): List<Holding> = withContext(Dispatchers.IO) {
        transaction(database) {
            Holdings.selectAll().map { it.toHoldingDomain() }
        }
    }

    override suspend fun insertHolding(holding: Holding): Long = withContext(ioDispatcher) {
        val id = transaction(database) {
            Holdings.insert {
                it[accountId] = holding.accountId.toInt()
                it[symbol] = holding.symbol
                it[name] = holding.name
                it[shares] = holding.shares
                it[costBasis] = holding.costBasis
            }[Holdings.id].value.toLong()
        }
        notifyHoldingsChanged()
        id
    }

    override suspend fun addHoldingPurchase(
        accountId: Long, symbol: String, name: String?, shares: Double, costBasis: Long,
        acquiredDate: Long, purpose: String?, notes: String?, paidFromCash: Boolean
    ): Long = withContext(ioDispatcher) {
        val holdingId = transaction(database) {
            val id = recordPurchase(accountId.toInt(), symbol, name, shares, costBasis, acquiredDate, purpose, notes)
            // Shares that cost nothing (a gift) moved no cash.
            if (paidFromCash && costBasis != 0L) insertBuyDebit(accountId.toInt(), normalizeSymbol(symbol), costBasis, acquiredDate)
            id.toLong()
        }
        notifyLotsChanged()
        notifyHoldingsChanged()
        if (paidFromCash) onCashChanged()
        holdingId
    }

    override suspend fun updateHolding(holding: Holding): Unit = withContext(ioDispatcher) {
        val renamed = transaction(database) {
            val old = Holdings.selectAll().where { Holdings.id eq holding.id.toInt() }.singleOrNull()
            val renamed = old != null && old[Holdings.symbol] != holding.symbol
            if (renamed) renameTrades(old[Holdings.accountId].value, old[Holdings.symbol], holding.symbol)
            Holdings.update({ Holdings.id eq holding.id.toInt() }) {
                it[symbol] = holding.symbol
                it[name] = holding.name
                // Shares and cost basis are derived from the lots; writing the caller's copy would
                // roll back lot changes made since it was read (TODO 0.40).
            }
            // Renaming the symbol away may leave the old one held nowhere (TODO 0.44a).
            pruneOrphanManualPrices()
            renamed
        }
        if (renamed) notifySalesChanged()
        notifyHoldingsChanged()
    }

    /**
     * Sales, short sales and share events are kept by symbol, so they follow a holding whose symbol changes:
     * undoing a sale then puts the shares back in it (TODO 7.11). Call inside a DB transaction.
     */
    private fun renameTrades(accountId: Int, from: String, to: String) {
        LotSales.update({ (LotSales.accountId eq accountId) and (LotSales.symbol eq from) }) { it[symbol] = to }
        AppliedShareEvents.update({ (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.symbol eq from) }) { it[symbol] = to }
        DeletedTradeRows.update({ (DeletedTradeRows.accountId eq accountId) and (DeletedTradeRows.symbol eq from) }) { it[symbol] = to }
        ShortSales.update({ (ShortSales.accountId eq accountId) and (ShortSales.symbol eq from) }) { it[symbol] = to }
        OtherGains.update({ (OtherGains.accountId eq accountId) and (OtherGains.symbol eq from) }) { it[symbol] = to }
    }

    override suspend fun deleteHolding(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            // Delete related records first to avoid FK constraint violations
            HoldingSnapshots.deleteWhere { HoldingSnapshots.holdingId eq id.toInt() }
            HoldingLots.deleteWhere { HoldingLots.holdingId eq id.toInt() }
            DividendEvents.deleteWhere { DividendEvents.holdingId eq id.toInt() }
            // Then delete the holding
            Holdings.deleteWhere { Holdings.id eq id.toInt() }
            // A symbol bought again later starts on quotes, not a forgotten manual price (TODO 0.44a).
            pruneOrphanManualPrices()
        }
        notifyHoldingsChanged()
    }

    override suspend fun insertHoldingLot(lot: HoldingLot, paidFromCash: Boolean): Long = withContext(ioDispatcher) {
        val lotId = transaction(database) {
            val holding = Holdings.selectAll().where { Holdings.id eq lot.holdingId.toInt() }.singleOrNull()
                ?: throw IllegalArgumentException("Holding ${lot.holdingId} does not exist")
            val insertedId = HoldingLots.insert {
                it[holdingId] = lot.holdingId.toInt()
                it[acquiredDate] = lot.acquiredDate
                it[purpose] = lot.purpose
                it[shares] = lot.shares
                it[costBasis] = lot.costBasis
                it[notes] = lot.notes
                it[dateUnknown] = lot.dateUnknown
                it[covered] = lot.covered
            }[HoldingLots.id].value.toLong()

            recalculateHoldingTotals(lot.holdingId.toInt())
            if (paidFromCash && lot.costBasis != 0L) {
                insertBuyDebit(holding[Holdings.accountId].value, holding[Holdings.symbol], lot.costBasis, lot.acquiredDate)
            }
            insertedId
        }
        notifyLotsChanged()
        notifyHoldingsChanged()
        if (paidFromCash) onCashChanged()
        lotId
    }

    override suspend fun updateHoldingLot(lot: HoldingLot): Unit = withContext(ioDispatcher) {
        val salesFixed = transaction(database) {
            val wasUnknown = HoldingLots.selectAll().where { HoldingLots.id eq lot.id.toInt() }
                .singleOrNull()?.get(HoldingLots.dateUnknown) ?: false
            HoldingLots.update({ HoldingLots.id eq lot.id.toInt() }) {
                it[acquiredDate] = lot.acquiredDate
                it[purpose] = lot.purpose
                it[shares] = lot.shares
                it[costBasis] = lot.costBasis
                it[notes] = lot.notes
                it[dateUnknown] = lot.dateUnknown
            }
            recalculateHoldingTotals(lot.holdingId.toInt())
            // The real date entered for an unknown-date lot (TODO 0.44b) is also the purchase date of
            // shares already sold from it, except a sale before that date, which can't have been.
            if (wasUnknown && !lot.dateUnknown) {
                LotSales.update({
                    (LotSales.lotId eq lot.id.toInt()) and (LotSales.dateUnknown eq true) and
                        (LotSales.saleDate greaterEq lot.acquiredDate)
                }) {
                    it[LotSales.acquiredDate] = lot.acquiredDate
                    it[LotSales.dateUnknown] = false
                } + datedReturnOfCapitalGains(lot.id.toInt(), lot.acquiredDate) > 0
            } else {
                false
            }
        }
        notifyLotsChanged()
        if (salesFixed) notifySalesChanged()
        notifyHoldingsChanged()
    }

    override suspend fun deleteHoldingLot(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            val holdingId = HoldingLots
                .selectAll().where { HoldingLots.id eq id.toInt() }
                .singleOrNull()
                ?.get(HoldingLots.holdingId)
                ?.value

            HoldingLots.deleteWhere { HoldingLots.id eq id.toInt() }

            holdingId?.let { recalculateHoldingTotals(it) }
        }
        notifyLotsChanged()
        notifyHoldingsChanged()
    }

    override suspend fun sellShares(
        holdingId: Long, shares: Double, proceeds: Long, saleDate: Long, lotId: Long?, depositToCash: Boolean
    ): List<LotSale> = withContext(ioDispatcher) {
        require(shares.isFinite() && shares > 0.0) { "Enter how many shares were sold." }
        require(proceeds >= 0) { "Proceeds can't be negative." }
        val sales = transaction(database) {
            val holding = Holdings.selectAll().where { Holdings.id eq holdingId.toInt() }.singleOrNull()
                ?: throw IllegalArgumentException("Holding $holdingId does not exist")
            val hid = holding[Holdings.id].value
            val accountId = holding[Holdings.accountId].value
            val symbol = holding[Holdings.symbol]
            ensureLotsExist(hid)
            val recorded = recordSale(hid, accountId, symbol, shares, proceeds, saleDate, lotId)
            val creditId = if (depositToCash) insertSellCredit(accountId, symbol, proceeds, saleDate) else null
            linkSellCredit(recorded, creditId)
        }
        notifyLotsChanged()
        notifySalesChanged()
        notifyHoldingsChanged()
        if (depositToCash) onCashChanged()
        sales
    }

    override suspend fun undoSale(saleId: Long): Unit = withContext(ioDispatcher) {
        val cashRemoved = transaction(database) {
            val row = LotSales.selectAll().where { LotSales.id eq saleId.toInt() }.singleOrNull()
                ?: throw IllegalArgumentException("That sale no longer exists.")
            val group = row[LotSales.saleGroupId]
            val rows = if (group == null) listOf(row) else {
                LotSales.selectAll().where { LotSales.saleGroupId eq group }.orderBy(LotSales.id).toList()
            }
            val accountId = row[LotSales.accountId].value
            val symbol = row[LotSales.symbol]

            // Check the credit before writing anything. One deleted from the register is skipped.
            val credits = rows.mapNotNull { it[LotSales.cashTransactionId] }.distinct().mapNotNull { id ->
                Transactions.selectAll().where { Transactions.id eq id }.singleOrNull()
            }
            // A split or return of capital since the sale changed what its shares are and cost
            // (TODO 3.7); putting the sold shares back as they were would get both wrong.
            val saleDate = row[LotSales.saleDate]
            val laterAdjustment = AppliedShareEvents.selectAll()
                .where {
                    (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.symbol eq symbol) and
                        (AppliedShareEvents.kind inList listOf("SPLIT", "RETOFCAP")) and (AppliedShareEvents.date greater saleDate)
                }
                .limit(1).singleOrNull()
            require(laterAdjustment == null) {
                val kind = if (laterAdjustment!![AppliedShareEvents.kind] == "SPLIT") "split" else "return of capital"
                "$symbol has had a $kind since this sale, so its shares can't be put back as they were. " +
                    "Adjust the lots by hand instead."
            }
            // A split dated by the sale but entered after it changed the lots, not the shares already sold (TODO 7.10).
            val recordedAt = rows.mapNotNull { it[LotSales.recordedAt] }.minOrNull()
            val splitEnteredSince = if (recordedAt == null) emptyList() else AppliedShareEvents.select(AppliedShareEvents.date)
                .where {
                    (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.symbol eq symbol) and
                        (AppliedShareEvents.kind eq "SPLIT") and (AppliedShareEvents.date lessEq saleDate) and
                        (AppliedShareEvents.recordedAt greater recordedAt)
                }
                .map { it[AppliedShareEvents.date] }
            require(splitEnteredSince.isEmpty()) {
                "The $symbol split on ${splitEnteredSince.first().toCalendarDate()} was entered after this sale, so its shares can't be put " +
                    "back as they were. Adjust the lots by hand instead."
            }
            for (credit in credits) {
                require(credit[Transactions.accountId].value == accountId) {
                    "The Sell $symbol deposit has been moved to another account. Move it back or delete it before undoing the sale."
                }
                require(!credit[Transactions.isReconciled]) {
                    "The Sell $symbol deposit has been reconciled. Unreconcile it in the register before undoing the sale."
                }
                require(credit[Transactions.transferId] == null) {
                    "The Sell $symbol deposit is now part of a transfer. Remove the transfer before undoing the sale."
                }
            }

            val hid = Holdings.selectAll()
                .where { (Holdings.accountId eq accountId) and (Holdings.symbol eq symbol) }
                .singleOrNull()?.get(Holdings.id)?.value
                ?: Holdings.insertAndGetId {
                    it[Holdings.accountId] = accountId
                    it[Holdings.symbol] = symbol
                    it[Holdings.name] = null
                    it[Holdings.shares] = 0.0
                    it[Holdings.costBasis] = 0L
                }.value
            // Legacy shares without lots must become a lot first, or the totals below would drop them.
            ensureLotsExist(hid)
            val saleRowIds = rows.map { it[LotSales.id].value }
            rows.forEach { restoreSoldLot(hid, it, saleRowIds) }
            LotSales.deleteWhere { LotSales.id inList saleRowIds }
            // If its deposit had been deleted, the file may bring the undone sale back (TODO 7.8).
            DeletedTradeRows.deleteWhere {
                (DeletedTradeRows.accountId eq accountId) and
                    (DeletedTradeRows.transactionId inList rows.mapNotNull { it[LotSales.cashTransactionId] })
            }
            for (credit in credits) {
                // FK on: the credit's tags, splits and attachments go first.
                val creditId = credit[Transactions.id].value
                TransactionTags.deleteWhere { TransactionTags.transactionId eq creditId }
                SplitItems.deleteWhere { SplitItems.transactionId eq creditId }
                deleteTransactionAttachments(creditId.toLong())
                Transactions.deleteWhere { Transactions.id eq creditId }
            }
            recalculateHoldingTotals(hid)
            credits.isNotEmpty()
        }
        notifyLotsChanged()
        notifySalesChanged()
        notifyHoldingsChanged()
        if (cashRemoved) onCashChanged()
    }

    /**
     * Puts one sale row's shares and cost back (TODO 3.5): into the lot it came from when that lot
     * is still in holding [hid], else into a re-created lot with the sold lot's date, purpose and
     * notes. Other sales of the old lot (not in [saleRowIds]) are re-pointed at the new one, so
     * undoing them later adds to it rather than making another. Call inside a DB transaction.
     */
    private fun restoreSoldLot(hid: Int, sale: ResultRow, saleRowIds: List<Int>) {
        val soldShares = sale[LotSales.shares]
        val soldCost = sale[LotSales.costBasis]
        val oldLotId = sale[LotSales.lotId]
        val lot = oldLotId?.let { id ->
            HoldingLots.selectAll().where { (HoldingLots.id eq id) and (HoldingLots.holdingId eq hid) }.singleOrNull()
        }
        if (lot != null) {
            HoldingLots.update({ HoldingLots.id eq lot[HoldingLots.id] }) {
                it[HoldingLots.shares] = lot[HoldingLots.shares] + soldShares
                it[HoldingLots.costBasis] = lot[HoldingLots.costBasis] + soldCost
            }
            return
        }
        val newLotId = HoldingLots.insertAndGetId {
            it[HoldingLots.holdingId] = hid
            it[HoldingLots.acquiredDate] = sale[LotSales.acquiredDate]
            it[HoldingLots.purpose] = sale[LotSales.lotPurpose]
            it[HoldingLots.shares] = soldShares
            it[HoldingLots.costBasis] = soldCost
            it[HoldingLots.notes] = sale[LotSales.lotNotes]
            it[HoldingLots.dateUnknown] = sale[LotSales.dateUnknown]
            // As the lot last stood: its newest sale, which may not be the one being undone (TODO 3.6).
            it[HoldingLots.covered] = oldLotId?.let { id ->
                LotSales.select(LotSales.lotCovered).where { LotSales.lotId eq id }
                    .orderBy(LotSales.id to SortOrder.DESC).limit(1).single()[LotSales.lotCovered]
            } ?: sale[LotSales.lotCovered]
        }.value
        if (oldLotId != null) {
            LotSales.update({ (LotSales.lotId eq oldLotId) and (LotSales.id notInList saleRowIds) }) {
                it[LotSales.lotId] = newLotId
            }
        }
    }

    override fun getSales(holdingId: Long): Flow<List<LotSale>> =
        salesRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    val holding = Holdings.selectAll().where { Holdings.id eq holdingId.toInt() }.singleOrNull()
                        ?: return@transaction emptyList()
                    LotSales.selectAll()
                        .where { (LotSales.accountId eq holding[Holdings.accountId]) and (LotSales.symbol eq holding[Holdings.symbol]) }
                        .orderBy(LotSales.saleDate to SortOrder.DESC, LotSales.id to SortOrder.ASC)
                        .map { it.toSaleDomain() }
                }
            }
        }

    override suspend fun getAllSales(): List<LotSale> = withContext(ioDispatcher) { loadAllSales() }

    private fun loadAllSales(): List<LotSale> = transaction(database) {
        val sheltered = taxAdvantagedAccountIds()
        val splits = recordedSplits()
        fun splitFactor(symbol: String, sale: LotSale) = splits[normalizeSymbol(symbol)].orEmpty()
            .filter { split -> split.dateFor(sale.accountId) > sale.saleDate }
            .fold(1.0) { factor, split -> factor * split.ratio }
        val identical = readIdenticalSymbolGroups().flatMap { group -> group.map { it to group } }.toMap()
        LotSales.selectAll()
            .orderBy(LotSales.saleDate to SortOrder.ASC, LotSales.id to SortOrder.ASC)
            .map {
                it.toSaleDomain().let { sale ->
                    sale.copy(
                        taxAdvantaged = sale.accountId in sheltered,
                        splitFactor = splitFactor(sale.symbol, sale),
                        identicalSymbols = identical[normalizeSymbol(sale.symbol)].orEmpty().associateWith { splitFactor(it, sale) }
                    )
                }
            }
    }

    override suspend fun getIdenticalSymbolGroups(): List<List<String>> = withContext(ioDispatcher) {
        transaction(database) { readIdenticalSymbolGroups() }
    }

    override suspend fun addIdenticalSymbolGroup(symbols: Collection<String>): Unit =
        changeIdenticalSymbols { writeIdenticalSymbolGroup(symbols) }

    override suspend fun removeIdenticalSymbolGroup(symbol: String): Unit =
        changeIdenticalSymbols { deleteIdenticalSymbolGroup(symbol) }

    /** Wash sales change with the groups, so every figure built on lots and sales is worked out again. */
    private suspend fun changeIdenticalSymbols(change: () -> Unit): Unit = withContext(ioDispatcher) {
        transaction(database) { change() }
        notifyLotsChanged()
        notifySalesChanged()
        notifyHoldingsChanged()
    }

    /** One stock split, with the date each account that imported it gave (brokers can differ by a few days). */
    private class RecordedSplit(val ratio: Double, val dates: MutableMap<Long, Long>) {
        fun dateFor(accountId: Long): Long = dates[accountId] ?: dates.values.min()
    }

    /** Every imported split by symbol. Call inside a transaction. */
    private fun recordedSplits(): Map<String, List<RecordedSplit>> {
        val splits = mutableMapOf<String, MutableList<RecordedSplit>>()
        AppliedShareEvents.selectAll().where { AppliedShareEvents.kind eq "SPLIT" }
            .orderBy(AppliedShareEvents.date to SortOrder.ASC, AppliedShareEvents.id to SortOrder.ASC)
            .forEach { row ->
                val ratio = row[AppliedShareEvents.ratio] ?: return@forEach
                val account = row[AppliedShareEvents.accountId].value.toLong()
                val date = row[AppliedShareEvents.date]
                val ofSymbol = splits.getOrPut(normalizeSymbol(row[AppliedShareEvents.symbol])) { mutableListOf() }
                // The same split imported into another account.
                val same = ofSymbol.lastOrNull {
                    it.ratio == ratio && account !in it.dates && date - it.dates.values.min() <= SAME_SPLIT_WINDOW_MS
                }
                if (same != null) same.dates[account] = date else ofSymbol += RecordedSplit(ratio, mutableMapOf(account to date))
            }
        return splits
    }

    /** Ids of the accounts marked tax-advantaged (IRA/401k, TODO 3.6). Call inside a transaction. */
    private fun taxAdvantagedAccountIds(): Set<Long> =
        Accounts.select(Accounts.id).where { Accounts.isTaxAdvantaged eq true }
            .map { it[Accounts.id].value.toLong() }.toSet()

    override suspend fun getAllHeldLots(): List<HeldLot> = withContext(ioDispatcher) { loadAllHeldLots() }

    private fun loadAllHeldLots(): List<HeldLot> = transaction(database) {
        HoldingLots.innerJoin(Holdings, { holdingId }, { Holdings.id })
            .selectAll()
            .orderBy(HoldingLots.acquiredDate to SortOrder.ASC, HoldingLots.id to SortOrder.ASC)
            .map {
                HeldLot(
                    lotId = it[HoldingLots.id].value.toLong(),
                    accountId = it[Holdings.accountId].value.toLong(),
                    symbol = it[Holdings.symbol],
                    acquiredDate = it[HoldingLots.acquiredDate],
                    shares = it[HoldingLots.shares],
                    holdingId = it[HoldingLots.holdingId].value.toLong(),
                    dateUnknown = it[HoldingLots.dateUnknown]
                )
            }
            .let { lots ->
                val sheltered = taxAdvantagedAccountIds()
                lots.map { it.copy(taxAdvantaged = it.accountId in sheltered) }
            }
    }

    override fun getShortPositions(): Flow<List<ShortPosition>> =
        combine(holdingsRefreshTrigger, pricesRefreshTrigger) { _, _ -> Unit }.map {
            withContext(ioDispatcher) {
                transaction(database) {
                    val manual = manuallyPricedSymbols()
                    val names = Accounts.select(Accounts.id, Accounts.name).associate { it[Accounts.id].value.toLong() to it[Accounts.name] }
                    val held = Holdings.select(Holdings.symbol).where { Holdings.shares greater SHARE_EPSILON }.map { it[Holdings.symbol] }.toSet()
                    ShortSales.selectAll().where { ShortSales.shares greater 0.0 }
                        .orderBy(ShortSales.symbol to SortOrder.ASC, ShortSales.openedDate to SortOrder.ASC, ShortSales.id to SortOrder.ASC)
                        .map { it.toShortSale() }
                        .groupBy { it.accountId to it.symbol }
                        .map { (key, shorts) ->
                            val (accountId, symbol) = key
                            ShortPosition(
                                accountId = accountId, accountName = names[accountId].orEmpty(), symbol = symbol,
                                name = shorts.firstNotNullOfOrNull { it.name }, shortSales = shorts,
                                currentPrice = SecurityPrices.selectAll().where { SecurityPrices.symbol eq symbol }
                                    .orderBy(SecurityPrices.date to SortOrder.DESC).limit(1).singleOrNull()?.get(SecurityPrices.price),
                                isManualPrice = symbol in manual, alsoHeld = symbol in held
                            )
                        }
                }
            }
        }

    override suspend fun getShortTrades(): ShortTrades = withContext(ioDispatcher) {
        transaction(database) {
            ShortTrades(
                sales = ShortSales.selectAll().orderBy(ShortSales.openedDate to SortOrder.DESC, ShortSales.id to SortOrder.DESC)
                    .map { it.toShortSale() },
                covers = OtherGains.selectAll().where { OtherGains.kind eq OtherGainKind.COVER.name }
                    .orderBy(OtherGains.gainDate to SortOrder.DESC, OtherGains.id to SortOrder.DESC).map { it.toOtherGain() }
            )
        }
    }

    override suspend fun getOtherGains(): List<OtherGain> = withContext(ioDispatcher) {
        transaction(database) {
            val sheltered = taxAdvantagedAccountIds()
            OtherGains.selectAll().orderBy(OtherGains.gainDate to SortOrder.ASC, OtherGains.id to SortOrder.ASC)
                .map { it.toOtherGain(sheltered) }
        }
    }

    override suspend fun undoShortSale(shortSaleId: Long) = undoShortTrade { deleteShortSale(shortSaleId.toInt()) }

    override suspend fun undoShortCover(gainId: Long) = undoShortTrade { deleteCover(gainId.toInt(), ::splitFactorSince) }

    private suspend fun undoShortTrade(undo: () -> Boolean): Unit = withContext(ioDispatcher) {
        val cashRemoved = transaction(database) { undo().also { pruneOrphanManualPrices() } }
        notifySalesChanged()
        notifyHoldingsChanged()
        if (cashRemoved) onCashChanged()
    }

    override suspend fun setLotCovered(lotId: Long, covered: Boolean): Unit = withContext(ioDispatcher) {
        transaction(database) {
            HoldingLots.update({ HoldingLots.id eq lotId.toInt() }) { it[HoldingLots.covered] = covered }
        }
        notifyLotsChanged()
    }

    override suspend fun setSaleCovered(saleId: Long, covered: Boolean): Unit = withContext(ioDispatcher) {
        transaction(database) {
            if (saleId < 0) OtherGains.update({ OtherGains.id eq -saleId.toInt() }) {
                it[OtherGains.covered] = covered
                if (covered) it[OtherGains.noForm1099B] = false
            } else LotSales.update({ LotSales.id eq saleId.toInt() }) {
                it[LotSales.covered] = covered
                if (covered) it[LotSales.noForm1099B] = false
            }
        }
        notifySalesChanged()
    }

    override suspend fun setSaleNoForm1099B(saleId: Long, none: Boolean): Unit = withContext(ioDispatcher) {
        transaction(database) {
            if (saleId < 0) OtherGains.update({ OtherGains.id eq -saleId.toInt() }) {
                it[OtherGains.noForm1099B] = none
                if (none) it[OtherGains.covered] = false
            } else LotSales.update({ LotSales.id eq saleId.toInt() }) {
                it[LotSales.noForm1099B] = none
                if (none) it[LotSales.covered] = false
            }
        }
        notifySalesChanged()
    }

    override suspend fun importInvestmentTransactions(
        accountId: Long,
        rows: List<ImportedInvestmentTransaction>
    ): InvestmentImportResult = withContext(ioDispatcher) {
        val account = accountId.toInt()
        val result = transaction(database) {
            forgetDeletedHoldings(account)
            val ids = rows.flatMap { it.storedIds }.distinct().chunked(1000)
            val existing = ids.flatMap { chunk ->
                Transactions.select(Transactions.importId)
                    .where { (Transactions.accountId eq account) and (Transactions.importId inList chunk) }
                    .mapNotNull { it[Transactions.importId] }
            }.toSet()
            val deleted = deletedTradeIds(accountId, ids.flatten())
            // Worked out before any row is applied, since the first one may create the holding.
            val shorts = shortTradeIds(account, ids.flatten())
            val alreadyIn = rows.filter { row ->
                row.storedIds.any { it in existing } || row.fitId in shorts || (row.storedIds.any { it in deleted } && tradeStillShows(account, row))
            }.map { it.fitId }.toSet()
            val taken = alreadyIn.toMutableSet()
            val fresh = rows.filter { taken.add(it.fitId) }
            // A split applied again (its row and holding were deleted) replaces the one recorded before.
            val replaced = fresh.flatMap { it.storedIds }.filter { it in deleted }.chunked(1000).flatMap { chunk ->
                DeletedTradeRows.select(DeletedTradeRows.transactionId)
                    .where { (DeletedTradeRows.accountId eq account) and (DeletedTradeRows.importId inList chunk) }
                    .map { it[DeletedTradeRows.transactionId] }
            }
            AppliedShareEvents.deleteWhere { (AppliedShareEvents.accountId eq account) and (AppliedShareEvents.transactionId inList replaced) }
            val notApplied = mutableListOf<String>()
            var imported = 0
            // Date order, and within a day: shares coming in, then splits and returns of capital,
            // then shares going out, so a sale finds the shares bought before it (post-split).
            for (row in fresh.sortedWith(compareBy({ it.date }, { sameDayOrder(it.action) }))) {
                val problem = applyImportedRow(account, row)
                if (problem == null) {
                    imported++
                    if (row.isCleared) Transactions.update({
                        (Transactions.accountId eq account) and (Transactions.importId inList row.storedIds)
                    }) { it[isCleared] = true }
                    DeletedTradeRows.deleteWhere { (DeletedTradeRows.accountId eq account) and (DeletedTradeRows.importId inList row.storedIds) }
                } else notApplied += problem
            }
            InvestmentImportResult(imported, rows.size - fresh.size, notApplied)
        }
        if (result.imported > 0) {
            notifyLotsChanged()
            notifySalesChanged()
            notifyHoldingsChanged()
            onCashChanged()
        }
        result
    }

    /**
     * Every import id [this] row's cash rows can carry: a reinvestment and a split paying cash in
     * lieu write two. Any one of them still stored means the row was imported (TODO 7.7).
     */
    private val ImportedInvestmentTransaction.storedIds: List<String>
        get() = listOf(fitId, fitId + REINVEST_BUY_SUFFIX, fitId + CASH_IN_LIEU_SUFFIX)

    /**
     * A holding deleted along with its register rows leaves nothing of those trades, so statements may
     * build it again, one at a time: forgets the deleted rows and share events of symbols no longer
     * here. A deleted sale's row is remembered while the sale itself is still recorded. Call inside a
     * DB transaction, before anything is imported.
     */
    private fun forgetDeletedHoldings(accountId: Int) {
        val held = Holdings.select(Holdings.symbol).where { Holdings.accountId eq accountId }.map { it[Holdings.symbol] }.toSet()
        val sold = LotSales.select(LotSales.symbol).where { LotSales.accountId eq accountId }.map { it[LotSales.symbol] }.toSet()
        val soldCash = LotSales.select(LotSales.cashTransactionId).where { LotSales.accountId eq accountId }
            .mapNotNull { it[LotSales.cashTransactionId] }.toSet()
        // So is a short trade's, and a split's that also changed the shares sold short.
        val (shorted, shortCash) = shortTradeRows(accountId)
        val splits = AppliedShareEvents.select(AppliedShareEvents.transactionId)
            .where { (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.kind eq "SPLIT") }
            .map { it[AppliedShareEvents.transactionId] }.toSet()
        val rows = DeletedTradeRows.selectAll().where { DeletedTradeRows.accountId eq accountId }.filter {
            val symbol = it[DeletedTradeRows.symbol]
            symbol != null && symbol !in held && !(symbol in sold && it[DeletedTradeRows.transactionId] in soldCash) &&
                it[DeletedTradeRows.transactionId] !in shortCash && !(symbol in shorted && it[DeletedTradeRows.transactionId] in splits)
        }.map { it[DeletedTradeRows.id].value }
        rows.chunked(1000).forEach { chunk -> DeletedTradeRows.deleteWhere { DeletedTradeRows.id inList chunk } }

        val events = AppliedShareEvents.selectAll().where { AppliedShareEvents.accountId eq accountId }.filter { event ->
            event[AppliedShareEvents.symbol] !in held &&
                !(event[AppliedShareEvents.kind] == "SPLIT" && event[AppliedShareEvents.symbol] in shorted) &&
                Transactions.selectAll().where { Transactions.id eq event[AppliedShareEvents.transactionId] }.empty()
        }.map { it[AppliedShareEvents.id].value }
        AppliedShareEvents.deleteWhere { AppliedShareEvents.id inList events }
    }

    /** Records in [AppliedShareEvents] what the register row [transactionId] did to the lots (TODO 7.13). */
    private fun recordShareEvent(accountId: Int, symbol: String, kind: String, date: Long, transactionId: Int, ratio: Double? = null) {
        AppliedShareEvents.insert {
            it[AppliedShareEvents.accountId] = accountId
            it[AppliedShareEvents.symbol] = symbol
            it[AppliedShareEvents.kind] = kind
            it[AppliedShareEvents.ratio] = ratio
            it[AppliedShareEvents.date] = date
            it[recordedAt] = Clock.System.now().toEpochMilliseconds()
            it[AppliedShareEvents.transactionId] = transactionId
        }
    }

    /**
     * True when what an imported trade did is still in the account though its cash row was deleted:
     * its holding is there, or for a sale the recorded sale. If the holding was deleted too, the
     * file may build it again (TODO 7.8). Call inside a DB transaction.
     */
    private fun tradeStillShows(accountId: Int, row: ImportedInvestmentTransaction): Boolean {
        val symbol = row.symbol?.let(::normalizeSymbol) ?: return false
        return Holdings.selectAll().where { (Holdings.accountId eq accountId) and (Holdings.symbol eq symbol) }.any() ||
            (row.action == InvestmentAction.SELL &&
                LotSales.selectAll().where { (LotSales.accountId eq accountId) and (LotSales.symbol eq symbol) }.any()) ||
            (row.action == InvestmentAction.SPLIT &&
                ShortSales.selectAll().where { (ShortSales.accountId eq accountId) and (ShortSales.symbol eq symbol) }.any())
    }

    /** Splits of [symbol] already recorded in the account and dated after [date], oldest first, as date and ratio. */
    private fun splitsAfter(accountId: Int, symbol: String, date: Long): List<Pair<Long, Double?>> =
        AppliedShareEvents.selectAll()
            .where {
                (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.symbol eq symbol) and
                    (AppliedShareEvents.kind eq "SPLIT") and (AppliedShareEvents.date greater date)
            }
            .orderBy(AppliedShareEvents.date)
            .map { it[AppliedShareEvents.date] to it[AppliedShareEvents.ratio] }

    /**
     * [row]'s share count in the shares the holding's lots are kept in: a file from before a split
     * that is already recorded counts pre-split shares (TODO 7.12). The cost doesn't change.
     */
    private fun sharesAfterSplits(accountId: Int, symbol: String, row: ImportedInvestmentTransaction, date: Long): Double =
        splitsAfter(accountId, symbol, date).fold(row.shares) { shares, (_, ratio) -> shares * (ratio ?: 1.0) }

    /** Today's shares per share of [symbol] on [date], by the splits recorded since. */
    private fun splitFactorSince(accountId: Int, symbol: String, date: Long): Double =
        splitsAfter(accountId, symbol, date).fold(1.0) { factor, (_, ratio) -> factor * (ratio ?: 1.0) }

    /**
     * Why shares can't leave [symbol] on [date], if a later split is already recorded: the lots are
     * now in post-split shares and the file's count isn't (TODO 7.9). Null when there is none.
     */
    private fun splitAlreadyApplied(accountId: Int, symbol: String, row: ImportedInvestmentTransaction, date: Long, what: String): String? {
        val split = splitsAfter(accountId, symbol, date).firstOrNull() ?: return null
        return "$what: the split on ${split.first.toCalendarDate()} has already been applied. " +
            "Enter this by hand as ${formatShares(sharesAfterSplits(accountId, symbol, row, date))} shares, its count after the split."
    }

    /** False for NaN, an infinity or an absurd count, which no comparison or sum can be trusted with. */
    private fun usableShares(shares: Double): Boolean = kotlin.math.abs(shares) < AmountParser.MAX_SHARES

    /** Applies one statement row; returns why it couldn't be applied (having written nothing), or null. */
    private fun Transaction.applyImportedRow(accountId: Int, row: ImportedInvestmentTransaction): String? {
        val date = row.date.toStoredMillis()
        val symbol = row.symbol?.let(::normalizeSymbol)?.ifEmpty { null }
        val what = listOfNotNull(actionLabel(row.action), symbol, "on ${row.date}").joinToString(" ")
        val noSecurity = "$what: the file gives no security or share count."
        if (!usableShares(row.shares)) return "$what: the file's share count isn't a usable number."
        if (symbol != null && row.shares > 0.0 && sharesAfterSplits(accountId, symbol, row, date).let { it <= 0.0 || !usableShares(it) }) {
            return "$what: the file's share count isn't a usable number after the splits since then."
        }
        when (row.action) {
            InvestmentAction.BUY -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                recordPurchase(accountId, symbol, row.securityName, sharesAfterSplits(accountId, symbol, row, date), row.amount, date, null, IMPORTED_NOTE)
                insertBuyDebit(accountId, symbol, row.amount, date, row.fitId)
            }
            InvestmentAction.SELL -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                splitAlreadyApplied(accountId, symbol, row, date, what)?.let { return it }
                val holding = Holdings.selectAll()
                    .where { (Holdings.accountId eq accountId) and (Holdings.symbol eq symbol) }
                    .singleOrNull()
                    ?: return "$what: no $symbol is held in this account. Enter the purchase, then import again."
                val hid = holding[Holdings.id].value
                ensureLotsExist(hid)
                val held = lotsOn(hid, date, strictlyBefore = false).sumOf { it[HoldingLots.shares] }
                if (row.shares > held + SHARE_EPSILON) {
                    return "$what: sells ${formatShares(row.shares)} shares but only ${formatShares(held)} were held. " +
                        "Enter the earlier purchases, then import again."
                }
                val recorded = recordSale(hid, accountId, symbol, row.shares, row.amount, date, lotId = null)
                linkSellCredit(recorded, insertSellCredit(accountId, symbol, row.amount, date, row.fitId))
            }
            InvestmentAction.SELL_SHORT -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                shortSaleProblem(accountId, symbol, date)?.let { return "$what: $it" }
                val cashId = insertCashRow(accountId, row.amount, date, "Sell short $symbol", "SHORT", transferCategoryId(), row.fitId)
                recordShortSale(
                    accountId, symbol, row.securityName, sharesAfterSplits(accountId, symbol, row, date), row.shares, row.amount, date, row.fitId, cashId
                )
            }
            InvestmentAction.BUY_TO_COVER -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                val factor = splitFactorSince(accountId, symbol, date)
                coverProblem(accountId, symbol, row.shares, factor, date)?.let { return "$what: $it" }
                val cashId = insertCashRow(accountId, -row.amount, date, "Buy to cover $symbol", "COVER", transferCategoryId(), row.fitId)
                recordCover(accountId, symbol, row.shares, factor, row.amount, date, row.fitId, cashId)
                pruneOrphanManualPrices()
            }
            InvestmentAction.INCOME -> insertIncome(accountId, row, symbol, date, reinvested = false)
            InvestmentAction.REINVEST -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                insertIncome(accountId, row, symbol, date, reinvested = true)
                recordPurchase(accountId, symbol, row.securityName, sharesAfterSplits(accountId, symbol, row, date), row.amount, date, "Dividend reinvestment", IMPORTED_NOTE)
                // Its own import id: the FITID is already the income row's.
                insertBuyDebit(accountId, symbol, row.amount, date, row.fitId + REINVEST_BUY_SUFFIX)
            }
            InvestmentAction.CASH -> insertCashRow(accountId, row.amount, date, row.memo, "CASH", null, row.fitId)
            InvestmentAction.SPLIT -> {
                if (symbol == null) return noSecurity
                return applySplit(accountId, symbol, row, date, what)
            }
            InvestmentAction.RETURN_OF_CAPITAL -> {
                if (symbol == null || row.amount <= 0L) return "$what: the file gives no security or amount."
                return applyReturnOfCapital(accountId, symbol, row, date, what)
            }
            InvestmentAction.SHARES_IN -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                if (row.amount < 0L) return "$what: the file gives a negative cost basis."
                val acquired = (row.acquiredDate ?: row.date).toStoredMillis()
                recordPurchase(accountId, symbol, row.securityName, sharesAfterSplits(accountId, symbol, row, date), row.amount, acquired, null, IMPORTED_NOTE)
                insertCashRow(accountId, 0L, date, "Shares in $symbol", "SHRSIN", transferCategoryId(), row.fitId)
            }
            InvestmentAction.SHARES_OUT -> {
                if (symbol == null || row.shares <= 0.0) return noSecurity
                splitAlreadyApplied(accountId, symbol, row, date, what)?.let { return it }
                val hid = heldHoldingId(accountId, symbol)
                    ?: return "$what: no $symbol is held in this account. Enter the purchase, then import again."
                val held = lotsOn(hid, date, strictlyBefore = false).sumOf { it[HoldingLots.shares] }
                if (row.shares > held + SHARE_EPSILON) {
                    return "$what: moves out ${formatShares(row.shares)} shares but only ${formatShares(held)} were held. " +
                        "Enter the earlier purchases, then import again."
                }
                removeSharesFifo(hid, row.shares, date)
                val rowId = insertCashRow(accountId, 0L, date, "Shares out $symbol", "SHRSOUT", transferCategoryId(), row.fitId)
                recordShareEvent(accountId, symbol, "SHRSOUT", date, rowId)
            }
            // Moves within the account between sub-accounts: no change to its cash or holdings.
            InvestmentAction.JOURNAL -> insertCashRow(accountId, 0L, date, row.memo ?: "Journal", "JOURNAL", transferCategoryId(), row.fitId)
        }
        return null
    }

    /** The holding of [symbol] in the account, with any legacy shares made into a lot; null if none. */
    private fun Transaction.heldHoldingId(accountId: Int, symbol: String): Int? {
        val hid = Holdings.selectAll()
            .where { (Holdings.accountId eq accountId) and (Holdings.symbol eq symbol) }
            .singleOrNull()?.get(Holdings.id)?.value ?: return null
        ensureLotsExist(hid)
        return hid
    }

    /**
     * The holding's lots acquired by [date] (before it, if [strictlyBefore]), oldest first. A lot whose
     * purchase date is unknown counts as held on any date: its stored date is only a placeholder.
     */
    private fun lotsOn(hid: Int, date: Long, strictlyBefore: Boolean): List<ResultRow> =
        HoldingLots.selectAll()
            .where {
                (HoldingLots.holdingId eq hid) and
                    ((HoldingLots.dateUnknown eq true) or
                        (if (strictlyBefore) HoldingLots.acquiredDate less date else HoldingLots.acquiredDate lessEq date))
            }
            .orderBy(HoldingLots.acquiredDate to SortOrder.ASC, HoldingLots.id to SortOrder.ASC)
            .toList()

    /**
     * A stock split (TODO 3.7): every lot bought before the split date gets [ImportedInvestmentTransaction.splitRatio]
     * times its shares at the same cost (shares bought on the date are already post-split). Cash
     * paid in lieu of a fractional share is recorded as a sale of that fraction, FIFO, and only
     * when the file's post-split share count leaves less than one share over; anything else is
     * refused rather than guessed. Returns why it couldn't be applied, or null.
     */
    private fun Transaction.applySplit(accountId: Int, symbol: String, row: ImportedInvestmentTransaction, date: Long, what: String): String? {
        val ratio = row.splitRatio?.takeIf { it > 0.0 && it.isFinite() } ?: return "$what: the file gives no split ratio."
        if (ratio !in 1e-6..1e6) return "$what: the file's split ratio isn't a usable number."
        // Shares that left on or after the split's date were counted after it, but were taken from pre-split lots (TODO 7.16).
        movedOutSince(accountId, symbol, date)?.let {
            return "$what: $symbol shares moved out on ${it.toCalendarDate()} are already recorded, and they were counted after this split. " +
                "Change the lots' shares by hand instead."
        }
        soldSince(accountId, symbol, date)?.let {
            return "$what: a sale of $symbol on ${it.toCalendarDate()} is already recorded, and its shares were counted after this split. " +
                "Undo every $symbol sale since the split in Manage Lots, import this file again, then import or enter those sales again."
        }
        coveredSince(accountId, symbol, date)?.let {
            return "$what: a cover of $symbol on ${it.toCalendarDate()} is already recorded, and its shares were counted after this split. " +
                "Undo every $symbol cover since the split under Short trades on the Investments screen, import this file again, then import those covers again."
        }
        val hid = heldHoldingId(accountId, symbol)
        val lots = hid?.let { lotsOn(it, date, strictlyBefore = true) }.orEmpty()
        val shortOpen = hasOpenShortBefore(accountId, symbol, date)
        if (lots.isEmpty() && !shortOpen) {
            return "$what: no $symbol was held before the split. Enter the purchases, then import again."
        }
        if (shortOpen) {
            // A broker may list the split once for the shares held and once for those sold short.
            val listed = AppliedShareEvents.selectAll().where {
                (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.symbol eq symbol) and
                    (AppliedShareEvents.kind eq "SPLIT") and (AppliedShareEvents.date eq date)
            }.any()
            if (listed) return "$what: a split of $symbol that day has already been applied to the shares held and sold short."
            if (row.amount != 0L) {
                return "$what: pays cash in lieu while a short sale of $symbol is open, and the file doesn't say which shares it is for."
            }
        }
        val heldAfter = lots.sumOf { it[HoldingLots.shares] } * ratio
        if (!usableShares(heldAfter) || !usableShares(openShortShares(accountId, symbol, date) * ratio)) {
            return "$what: the share count after the split isn't a usable number."
        }
        val fraction = heldAfter - row.shares
        if (row.amount > 0L && (row.shares <= 0.0 || fraction <= SHARE_EPSILON || fraction >= 1.0)) {
            return "$what: pays cash in lieu, but ${formatShares(heldAfter)} shares after the split don't leave " +
                "a fraction of a share against the file's ${formatShares(row.shares)}. Enter the split by hand."
        }
        if (row.amount < 0L) return "$what: the file gives a negative cash amount."
        for (lot in lots) {
            HoldingLots.update({ HoldingLots.id eq lot[HoldingLots.id] }) { it[HoldingLots.shares] = lot[HoldingLots.shares] * ratio }
        }
        if (hid != null) recalculateHoldingTotals(hid)
        splitOpenShorts(accountId, symbol, date, ratio)
        // The split's own row has no cash effect; it lists the split in the register and marks it imported.
        val splitRowId = insertCashRow(accountId, 0L, date, "Split $symbol ${formatSplitRatio(ratio)}", "SPLIT", transferCategoryId(), row.fitId)
        recordShareEvent(accountId, symbol, "SPLIT", date, splitRowId, ratio)
        if (row.amount > 0L && hid != null) {
            // A sale of the fraction, with its own deposit, so undoing that sale leaves the split in place.
            val sales = recordSale(hid, accountId, symbol, fraction, row.amount, date, lotId = null)
            val creditId = insertCashRow(
                accountId, row.amount, date, "Cash in lieu $symbol", "SELL", transferCategoryId(), row.fitId + CASH_IN_LIEU_SUFFIX
            )
            linkSellCredit(sales, creditId)
        }
        return null
    }

    /** The first recorded sale of [symbol] on or after [date], or null. */
    private fun soldSince(accountId: Int, symbol: String, date: Long): Long? = LotSales.select(LotSales.saleDate)
        .where { (LotSales.accountId eq accountId) and (LotSales.symbol eq symbol) and (LotSales.saleDate greaterEq date) }
        .minOfOrNull { it[LotSales.saleDate] }

    /** The first time on or after [date] that [symbol] shares were moved out of the account, or null. */
    private fun movedOutSince(accountId: Int, symbol: String, date: Long): Long? = AppliedShareEvents.select(AppliedShareEvents.date)
        .where {
            (AppliedShareEvents.accountId eq accountId) and (AppliedShareEvents.symbol eq symbol) and
                (AppliedShareEvents.kind eq "SHRSOUT") and (AppliedShareEvents.date greaterEq date)
        }
        .minOfOrNull { it[AppliedShareEvents.date] }

    /**
     * A return of capital (TODO 3.7): the cash is credited (not as income) and lowers the cost of
     * the lots held before the payment date, split by shares to the cent. What is above a lot's cost
     * is a capital gain on it with no shares sold ([OtherGainKind.RETOFCAP]). Refused when such a lot's
     * cost may not be its real one, and when shares sold or moved out since are already recorded: part
     * of it belongs to them (TODO 7.14).
     */
    private fun Transaction.applyReturnOfCapital(accountId: Int, symbol: String, row: ImportedInvestmentTransaction, date: Long, what: String): String? {
        val hid = heldHoldingId(accountId, symbol)
        val lots = hid?.let { lotsOn(it, date, strictlyBefore = true) }.orEmpty()
        val shares = lots.sumOf { it[HoldingLots.shares] }
        if (soldSince(accountId, symbol, date) != null || movedOutSince(accountId, symbol, date) != null) {
            return "$what: $symbol shares sold or moved out since then are already recorded, and part of this belongs to them. " +
                "Lower the cost of the lots by hand."
        }
        if (hid == null || lots.isEmpty() || shares <= SHARE_EPSILON) {
            return "$what: no $symbol was held before the payment. Enter the purchases, then import again."
        }
        // Cumulative rounding: each lot's cut is never negative and the cuts add up to the cent.
        var sharesSoFar = 0.0
        var cutSoFar = 0L
        val reductions = lots.mapIndexed { i, lot ->
            sharesSoFar += lot[HoldingLots.shares]
            val through = if (i == lots.lastIndex) row.amount else kotlin.math.round(row.amount * (sharesSoFar / shares)).toLong()
            val cut = through - cutSoFar
            cutSoFar = through
            lot to cut
        }
        val overCost = reductions.filter { (lot, cut) -> cut > lot[HoldingLots.costBasis] }
        if (overCost.isNotEmpty()) {
            val used = returnOfCapitalLots(accountId)
            if (overCost.any { (lot, _) -> lot[HoldingLots.costBasis] == 0L && lot[HoldingLots.id].value !in used }) {
                return "$what: a lot of $symbol has a cost of $0, which may mean its cost isn't known, so the gain can't be worked out. " +
                    "Enter its cost in Manage Lots, then import again."
            }
            val washed = heldLotWashAdjustments(loadAllSales(), loadAllHeldLots())
            if (overCost.any { (lot, _) -> lot[HoldingLots.id].value.toLong() in washed }) {
                return "$what: ${formatCents(row.amount)} is more than the cost of a lot whose basis was raised by a wash sale, so the gain can't be " +
                    "worked out. Enter it by hand."
            }
        }
        for ((lot, cut) in reductions) {
            HoldingLots.update({ HoldingLots.id eq lot[HoldingLots.id] }) {
                it[HoldingLots.costBasis] = (lot[HoldingLots.costBasis] - cut).coerceAtLeast(0L)
            }
        }
        recalculateHoldingTotals(hid)
        val rowId = insertCashRow(accountId, row.amount, date, "Return of capital $symbol", "RETOFCAP", transferCategoryId(), row.fitId)
        recordReturnOfCapitalGains(accountId, symbol, overCost, date, row.fitId, listOfNotNull(row.fitId, row.legacyFitId), rowId)
        recordShareEvent(accountId, symbol, "RETOFCAP", date, rowId)
        return null
    }

    /**
     * Takes [shares] out of the holding's lots acquired by [date], oldest first, each lot keeping
     * the cost of the shares left in it (TODO 3.7). Not a sale: no proceeds and no gain. Call after
     * checking the shares were held.
     */
    private fun Transaction.removeSharesFifo(hid: Int, shares: Double, date: Long) {
        var left = shares
        for (lot in lotsOn(hid, date, strictlyBefore = false)) {
            if (left <= SHARE_EPSILON) break
            val lotShares = lot[HoldingLots.shares]
            val take = minOf(lotShares, left)
            val id = lot[HoldingLots.id]
            if (lotShares - take <= SHARE_EPSILON) {
                HoldingLots.deleteWhere { HoldingLots.id eq id }
            } else {
                val lotCost = lot[HoldingLots.costBasis]
                HoldingLots.update({ HoldingLots.id eq id }) {
                    it[HoldingLots.shares] = lotShares - take
                    it[HoldingLots.costBasis] = lotCost - kotlin.math.round(lotCost * (take / lotShares)).toLong()
                }
            }
            left -= take
        }
        recalculateHoldingTotals(hid)
    }

    /** The cash credit of an income row, filed under the matching income category, plus the holding's dividend record. */
    private fun Transaction.insertIncome(
        accountId: Int, row: ImportedInvestmentTransaction, symbol: String?, date: Long, reinvested: Boolean
    ) {
        val (label, categoryName) = when (row.incomeType?.uppercase()) {
            "DIV" -> "Dividend" to "Dividend Income"
            "INTEREST" -> "Interest" to "Interest Income"
            "CGLONG", "CGSHORT" -> "Capital gain" to "Investment Gains"
            else -> "Income" to null
        }
        val category = categoryName?.let { name ->
            Categories.select(Categories.id)
                .where { (Categories.name eq name) and (Categories.type eq "INCOME") }
                .firstOrNull()?.get(Categories.id)
        }
        insertCashRow(accountId, row.amount, date, listOfNotNull(label, symbol).joinToString(" "), "INCOME", category, row.fitId)

        if (symbol == null || row.incomeType?.uppercase() != "DIV") return
        val holding = Holdings.selectAll()
            .where { (Holdings.accountId eq accountId) and (Holdings.symbol eq symbol) }
            .singleOrNull() ?: return
        val shares = holding[Holdings.shares]
        DividendEvents.insert {
            it[DividendEvents.holdingId] = holding[Holdings.id]
            it[DividendEvents.symbol] = symbol
            it[DividendEvents.paymentDate] = date
            it[DividendEvents.amount] = row.amount
            it[DividendEvents.perShare] = if (shares > SHARE_EPSILON) kotlin.math.round(row.amount / shares).toLong() else 0L
            it[DividendEvents.shares] = shares
            it[DividendEvents.isReinvested] = reinvested
        }
    }

    override suspend fun getLatestPrice(symbol: String): SecurityPrice? = withContext(Dispatchers.IO) {
        transaction(database) {
            SecurityPrices
                .selectAll().where { SecurityPrices.symbol eq symbol }
                .orderBy(SecurityPrices.date to SortOrder.DESC)
                .limit(1)
                .singleOrNull()
                ?.toPriceDomain()
        }
    }

    override suspend fun updatePrice(symbol: String, price: Long, date: Long, previousClose: Long?): Unit = withContext(ioDispatcher) {
        transaction(database) { writePrice(symbol, price, date, previousClose) }
        notifyPricesChanged()
    }

    /**
     * One row per symbol per local day: the 15-minute auto-refresh overwrites today's price
     * instead of adding ~96 rows/day, and the previous row is then the prior day's close,
     * which is what "day change" compares against (H10). Call inside a transaction.
     */
    private fun writePrice(symbol: String, price: Long, date: Long, previousClose: Long?) {
        val tz = TimeZone.currentSystemDefault()
        val dayStart = Instant.fromEpochMilliseconds(date).toLocalDateTime(tz).date.atStartOfDayIn(tz).toEpochMilliseconds()
        val existing = SecurityPrices
            .selectAll().where { (SecurityPrices.symbol eq symbol) and (SecurityPrices.date eq dayStart) }
            .singleOrNull()

        if (existing != null) {
            SecurityPrices.update({
                (SecurityPrices.symbol eq symbol) and (SecurityPrices.date eq dayStart)
            }) {
                it[SecurityPrices.price] = price
                if (previousClose != null) it[SecurityPrices.previousClose] = previousClose
            }
        } else {
            SecurityPrices.insert {
                it[SecurityPrices.symbol] = symbol
                it[SecurityPrices.date] = dayStart
                it[SecurityPrices.price] = price
                it[SecurityPrices.previousClose] = previousClose
            }
        }
    }

    override suspend fun setManualPrice(symbol: String, price: Long, date: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            writePrice(symbol, price, date, previousClose = null)
            val now = Clock.System.now().toEpochMilliseconds()
            val flagged = ManualPriceSymbols.selectAll().where { ManualPriceSymbols.symbol eq symbol }.any()
            if (flagged) {
                ManualPriceSymbols.update({ ManualPriceSymbols.symbol eq symbol }) { it[setAt] = now }
            } else {
                ManualPriceSymbols.insert {
                    it[ManualPriceSymbols.symbol] = symbol
                    it[setAt] = now
                }
            }
        }
        notifyPricesChanged()
    }

    override suspend fun updateQuotedPrice(symbol: String, price: Long, date: Long, previousClose: Long?): Boolean =
        withContext(ioDispatcher) {
            val stored = transaction(database) {
                if (ManualPriceSymbols.selectAll().where { ManualPriceSymbols.symbol eq symbol }.any()) {
                    false
                } else {
                    writePrice(symbol, price, date, previousClose)
                    true
                }
            }
            if (stored) notifyPricesChanged()
            stored
        }

    override suspend fun getManuallyPricedSymbols(): Set<String> = withContext(ioDispatcher) {
        transaction(database) { manuallyPricedSymbols() }
    }

    override suspend fun clearManualPrice(symbol: String): Unit = withContext(ioDispatcher) {
        transaction(database) { ManualPriceSymbols.deleteWhere { ManualPriceSymbols.symbol eq symbol } }
        notifyPricesChanged()
    }

    override suspend fun getPriceHistory(symbol: String, limit: Int): List<SecurityPrice> = withContext(Dispatchers.IO) {
        transaction(database) {
            SecurityPrices
                .selectAll().where { SecurityPrices.symbol eq symbol }
                .orderBy(SecurityPrices.date to SortOrder.DESC)
                .limit(limit)
                .map { it.toPriceDomain() }
        }
    }

    private fun normalizeSymbol(symbol: String) = symbol.trim().uppercase()

    /**
     * Adds a lot to the account's holding of [symbol], creating the holding first. Returns the
     * holding id. Call inside a DB transaction.
     */
    private fun Transaction.recordPurchase(
        accountId: Int, symbol: String, name: String?, shares: Double, costBasis: Long,
        acquiredDate: Long, purpose: String?, notes: String?
    ): Int {
        val normalizedSymbol = normalizeSymbol(symbol)
        val existing = Holdings.selectAll()
            .where { (Holdings.accountId eq accountId) and (Holdings.symbol eq normalizedSymbol) }
            .singleOrNull()
        val id = if (existing != null) {
            val id = existing[Holdings.id].value
            // A legacy holding may carry shares with no lots yet; materialize them as a lot
            // first, or recalculating totals from lots would drop them.
            ensureLotsExist(id)
            if (existing[Holdings.name] == null && !name.isNullOrBlank()) {
                Holdings.update({ Holdings.id eq id }) { it[Holdings.name] = name }
            }
            id
        } else {
            Holdings.insert {
                it[Holdings.accountId] = accountId
                it[Holdings.symbol] = normalizedSymbol
                it[Holdings.name] = name?.ifBlank { null }
                it[Holdings.shares] = 0.0
                it[Holdings.costBasis] = 0L
            }[Holdings.id].value
        }
        HoldingLots.insert {
            it[HoldingLots.holdingId] = id
            it[HoldingLots.acquiredDate] = acquiredDate
            it[HoldingLots.purpose] = purpose
            it[HoldingLots.shares] = shares
            it[HoldingLots.costBasis] = costBasis
            it[HoldingLots.notes] = notes
        }
        recalculateHoldingTotals(id)
        return id
    }

    /**
     * The sale core of [sellShares]: draws [shares] from the holding's lots (FIFO, or only [lotId])
     * and records a [LotSale] per lot. Throws [IllegalArgumentException] before writing anything
     * when the shares weren't held. Call inside a DB transaction, after [ensureLotsExist].
     */
    private fun Transaction.recordSale(
        hid: Int, accountId: Int, symbol: String, shares: Double, proceeds: Long, saleDate: Long, lotId: Long?
    ): List<LotSale> {
        fun heldOnSaleDate(lot: ResultRow) = lot[HoldingLots.dateUnknown] || lot[HoldingLots.acquiredDate] <= saleDate
        val candidates = HoldingLots.selectAll()
            .where {
                val ofHolding = HoldingLots.holdingId eq hid
                if (lotId != null) ofHolding and (HoldingLots.id eq lotId.toInt()) else ofHolding
            }
            .orderBy(HoldingLots.acquiredDate to SortOrder.ASC, HoldingLots.id to SortOrder.ASC)
            .toList()
        if (lotId != null) {
            val lot = candidates.singleOrNull() ?: throw IllegalArgumentException("That lot no longer exists.")
            require(heldOnSaleDate(lot)) { "That lot was bought after the sale date." }
        }
        val lots = candidates.filter(::heldOnSaleDate)
        val available = lots.sumOf { it[HoldingLots.shares] }
        require(shares <= available + SHARE_EPSILON) {
            "Only ${formatShares(available)} shares " +
                (if (lotId != null) "are in that lot." else "of $symbol were held on the sale date.")
        }

        var sharesLeft = shares
        var proceedsLeft = proceeds
        val recorded = mutableListOf<LotSale>()
        val now = Clock.System.now().toEpochMilliseconds()
        for (lot in lots) {
            if (sharesLeft <= SHARE_EPSILON) break
            val lotShares = lot[HoldingLots.shares]
            val lotCost = lot[HoldingLots.costBasis]
            val take = minOf(lotShares, sharesLeft)
            val usesUpLot = lotShares - take <= SHARE_EPSILON
            val isLast = sharesLeft - take <= SHARE_EPSILON
            // Cost and proceeds are split by shares; the last slice takes the remainder so the
            // pieces add up to the cent.
            val cost = if (usesUpLot) lotCost else kotlin.math.round(lotCost * (take / lotShares)).toLong()
            // Never more than is left, or rounding up along the way would leave the last slice negative.
            val lotProceeds = if (isLast) proceedsLeft
                else minOf(proceedsLeft, kotlin.math.round(proceeds * (take / shares)).toLong())
            val sale = LotSale(
                accountId = accountId.toLong(),
                symbol = symbol,
                acquiredDate = lot[HoldingLots.acquiredDate],
                saleDate = saleDate,
                shares = take,
                costBasis = cost,
                proceeds = lotProceeds,
                lotPurpose = lot[HoldingLots.purpose],
                lotId = lot[HoldingLots.id].value.toLong(),
                dateUnknown = lot[HoldingLots.dateUnknown],
                covered = lot[HoldingLots.covered]
            )
            val saleId = LotSales.insert {
                it[LotSales.accountId] = accountId
                it[LotSales.symbol] = symbol
                it[LotSales.acquiredDate] = sale.acquiredDate
                it[LotSales.saleDate] = saleDate
                it[LotSales.shares] = take
                it[LotSales.costBasis] = cost
                it[LotSales.proceeds] = lotProceeds
                it[LotSales.lotPurpose] = sale.lotPurpose
                it[LotSales.lotId] = lot[HoldingLots.id].value
                it[LotSales.lotNotes] = lot[HoldingLots.notes]
                it[LotSales.dateUnknown] = sale.dateUnknown
                it[LotSales.recordedAt] = now
                it[LotSales.covered] = sale.covered
                it[LotSales.lotCovered] = sale.covered
            }[LotSales.id].value.toLong()
            recorded += sale.copy(id = saleId)

            val id = lot[HoldingLots.id]
            if (usesUpLot) {
                HoldingLots.deleteWhere { HoldingLots.id eq id }
            } else {
                HoldingLots.update({ HoldingLots.id eq id }) {
                    it[HoldingLots.shares] = lotShares - take
                    it[HoldingLots.costBasis] = lotCost - cost
                }
            }
            sharesLeft -= take
            proceedsLeft -= lotProceeds
        }
        recalculateHoldingTotals(hid)
        if (recorded.isEmpty()) return emptyList()
        // The rows of one sale share its first row's id, so undo can find them all (TODO 3.5).
        val groupId = recorded.first().id
        LotSales.update({ LotSales.id inList recorded.map { it.id.toInt() } }) { it[LotSales.saleGroupId] = groupId.toInt() }
        return recorded.map { it.copy(saleGroupId = groupId) }
    }

    /** Links a sale's rows to the "Sell SYMBOL" credit written with it, if any (TODO 3.5). Call inside a DB transaction. */
    private fun linkSellCredit(sales: List<LotSale>, creditId: Int?): List<LotSale> {
        if (creditId == null || sales.isEmpty()) return sales
        LotSales.update({ LotSales.id inList sales.map { it.id.toInt() } }) { it[LotSales.cashTransactionId] = creditId }
        return sales.map { it.copy(cashTransactionId = creditId.toLong()) }
    }

    private fun ResultRow.toHoldingDomain(): Holding {
        return Holding(
            id = this[Holdings.id].value.toLong(),
            accountId = this[Holdings.accountId].value.toLong(),
            symbol = this[Holdings.symbol],
            name = this[Holdings.name],
            shares = this[Holdings.shares],
            costBasis = this[Holdings.costBasis]
        )
    }

    private fun ResultRow.toLotDomain(): HoldingLot {
        return HoldingLot(
            id = this[HoldingLots.id].value.toLong(),
            holdingId = this[HoldingLots.holdingId].value.toLong(),
            acquiredDate = this[HoldingLots.acquiredDate],
            purpose = this[HoldingLots.purpose],
            shares = this[HoldingLots.shares],
            costBasis = this[HoldingLots.costBasis],
            notes = this[HoldingLots.notes],
            dateUnknown = this[HoldingLots.dateUnknown],
            covered = this[HoldingLots.covered]
        )
    }

    private fun ResultRow.toSaleDomain(): LotSale = LotSale(
        id = this[LotSales.id].value.toLong(),
        accountId = this[LotSales.accountId].value.toLong(),
        symbol = this[LotSales.symbol],
        acquiredDate = this[LotSales.acquiredDate],
        saleDate = this[LotSales.saleDate],
        shares = this[LotSales.shares],
        costBasis = this[LotSales.costBasis],
        proceeds = this[LotSales.proceeds],
        lotPurpose = this[LotSales.lotPurpose],
        saleGroupId = this[LotSales.saleGroupId]?.toLong(),
        cashTransactionId = this[LotSales.cashTransactionId]?.toLong(),
        lotId = this[LotSales.lotId]?.toLong(),
        covered = this[LotSales.covered],
        noForm1099B = this[LotSales.noForm1099B],
        dateUnknown = this[LotSales.dateUnknown]
    )

    private fun ResultRow.toPriceDomain(): SecurityPrice {
        return SecurityPrice(
            id = this[SecurityPrices.id].value.toLong(),
            symbol = this[SecurityPrices.symbol],
            date = this[SecurityPrices.date],
            price = this[SecurityPrices.price],
            previousClose = this[SecurityPrices.previousClose]
        )
    }

    private fun Transaction.ensureLotsExist(holdingId: Int) {
        val hasLots = HoldingLots
            .selectAll().where { HoldingLots.holdingId eq holdingId }
            .limit(1)
            .any()

        if (hasLots) return

        val holdingRow = Holdings
            .selectAll().where { Holdings.id eq holdingId }
            .singleOrNull() ?: return

        val sharesValue = holdingRow[Holdings.shares]
        val costBasisValue = holdingRow[Holdings.costBasis]

        if (sharesValue == 0.0 && costBasisValue == 0L) {
            return
        }

        HoldingLots.insert {
            it[this.holdingId] = holdingId
            it[acquiredDate] = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date.toStoredMillis()
            it[purpose] = LotDateUnknownMigration.MIGRATED_PURPOSE
            it[shares] = sharesValue
            it[costBasis] = costBasisValue
            it[notes] = LotDateUnknownMigration.MIGRATED_NOTES
            // No purchase date was stored, so the date above is a placeholder (TODO 0.44b).
            it[dateUnknown] = true
        }
        recalculateHoldingTotals(holdingId)
    }

    /**
     * The cash side of a purchase paid from the investment account: a "Buy SYMBOL" debit of the
     * cost, dated the acquired date and filed under the TRANSFER-type category so it is neither
     * income nor expense. Call inside the transaction that writes the lot (TODO 0.4).
     */
    private fun insertBuyDebit(accountId: Int, symbol: String, cost: Long, date: Long, importId: String? = null) =
        insertCashRow(accountId, -cost, date, "Buy $symbol", "BUY", transferCategoryId(), importId)

    /** The cash side of a sale: a "Sell SYMBOL" credit of the proceeds, like [insertBuyDebit] (TODO 3.1). */
    private fun insertSellCredit(accountId: Int, symbol: String, proceeds: Long, date: Long, importId: String? = null) =
        insertCashRow(accountId, proceeds, date, "Sell $symbol", "SELL", transferCategoryId(), importId)

    /** One row of the account's cash. [importId] is the statement row's FITID for imported rows (TODO 3.3). */
    private fun insertCashRow(
        accountId: Int, amount: Long, date: Long, memo: String?, type: String,
        categoryId: EntityID<Int>?, importId: String?
    ): Int {
        val now = Clock.System.now().toEpochMilliseconds()
        return Transactions.insertAndGetId {
            it[Transactions.accountId] = accountId
            it[Transactions.date] = date
            it[Transactions.amount] = amount
            it[Transactions.categoryId] = categoryId
            it[Transactions.memo] = memo
            it[Transactions.importId] = importId
            it[Transactions.transactionType] = type
            it[Transactions.createdAt] = now
            it[Transactions.updatedAt] = now
        }.value
    }

    private fun Transaction.recalculateHoldingTotals(holdingId: Int) {
        val shareSum = HoldingLots.shares.sum()
        val costSum = HoldingLots.costBasis.sum()

        val totals = HoldingLots
            .select(shareSum, costSum)
            .where { HoldingLots.holdingId eq holdingId }
            .singleOrNull()

        val totalShares = totals?.get(shareSum) ?: 0.0
        val totalCostBasis = totals?.get(costSum) ?: 0L

        Holdings.update({ Holdings.id eq holdingId }) {
            it[shares] = totalShares
            it[costBasis] = totalCostBasis
        }
    }

    private companion object {
        // Shares are Doubles; treat anything within this of zero as nothing left.
        const val SHARE_EPSILON = 1e-6
        /** Accounts' rows for one split are dated within this of each other. */
        const val SAME_SPLIT_WINDOW_MS = 7 * 24 * 60 * 60 * 1000L
        const val IMPORTED_NOTE = "Imported from brokerage statement"
        // Import id of the deposit for cash paid in lieu of a fractional share on a split (TODO 3.7).
        const val CASH_IN_LIEU_SUFFIX = ":cash-in-lieu"

        /** Within one day: shares in first, then splits and returns of capital, then shares out. */
        fun sameDayOrder(action: InvestmentAction): Int = when (action) {
            InvestmentAction.SPLIT, InvestmentAction.RETURN_OF_CAPITAL -> 1
            InvestmentAction.SELL, InvestmentAction.SHARES_OUT, InvestmentAction.BUY_TO_COVER -> 2
            else -> 0
        }

        fun actionLabel(action: InvestmentAction): String = when (action) {
            InvestmentAction.BUY -> "Buy"
            InvestmentAction.SELL -> "Sell"
            InvestmentAction.SELL_SHORT -> "Short sale"
            InvestmentAction.BUY_TO_COVER -> "Buy to cover"
            InvestmentAction.INCOME -> "Income"
            InvestmentAction.REINVEST -> "Reinvest"
            InvestmentAction.CASH -> "Cash"
            InvestmentAction.SPLIT -> "Split"
            InvestmentAction.RETURN_OF_CAPITAL -> "Return of capital"
            InvestmentAction.SHARES_IN -> "Shares in"
            InvestmentAction.SHARES_OUT -> "Shares out"
            InvestmentAction.JOURNAL -> "Journal"
        }

        fun formatCents(cents: Long): String =
            java.math.BigDecimal.valueOf(cents, 2).toPlainString()

        fun formatShares(shares: Double): String =
            java.math.BigDecimal(shares).setScale(8, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}

/** Those of [importIds] whose trade row was deleted from [accountId]'s register (TODO 7.8). Call inside a transaction. */
internal fun deletedTradeIds(accountId: Long, importIds: List<String>): Set<String> =
    importIds.distinct().chunked(1000).flatMap { chunk ->
        DeletedTradeRows.select(DeletedTradeRows.importId)
            .where { (DeletedTradeRows.accountId eq accountId.toInt()) and (DeletedTradeRows.importId inList chunk) }
            .map { it[DeletedTradeRows.importId] }
    }.toSet()

/** Symbols whose price was set by hand (TODO 0.44a). Call inside a transaction. */
internal fun manuallyPricedSymbols(): Set<String> =
    ManualPriceSymbols.selectAll().map { it[ManualPriceSymbols.symbol] }.toSet()

/**
 * Drops the manual-price flag of every symbol no holding holds any more (TODO 0.44a), so buying
 * it again later starts on quotes. Call inside a transaction, after deleting or renaming holdings.
 */
internal fun pruneOrphanManualPrices() {
    val held = Holdings.select(Holdings.symbol).map { it[Holdings.symbol] }.toSet() +
        ShortSales.select(ShortSales.symbol).where { ShortSales.shares greater 0.0 }.map { it[ShortSales.symbol] }
    val orphaned = manuallyPricedSymbols() - held
    if (orphaned.isNotEmpty()) ManualPriceSymbols.deleteWhere { ManualPriceSymbols.symbol inList orphaned }
}
