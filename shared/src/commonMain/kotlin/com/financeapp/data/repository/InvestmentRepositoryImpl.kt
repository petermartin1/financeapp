package com.financeapp.data.repository

import com.financeapp.domain.time.toStoredMillis
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.DividendEvents
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.SecurityPrices
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.SecurityPrice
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

    override fun notifyHoldingsChanged() {
        holdingsRefreshTrigger.value += 1
    }

    override fun notifyPricesChanged() {
        pricesRefreshTrigger.value += 1
    }

    private fun notifyLotsChanged() {
        lotsRefreshTrigger.value += 1
    }

    // Lot edits always also bump the holdings trigger, so holdings + prices covers every change.
    override fun observeChanges(): Flow<Unit> =
        combine(holdingsRefreshTrigger, pricesRefreshTrigger) { _, _ -> Unit }

    override fun getPortfolio(): Flow<List<HoldingWithPrice>> =
        combine(holdingsRefreshTrigger, pricesRefreshTrigger) { _, _ -> Unit }
            .map { _ ->
                withContext(ioDispatcher) {
                    transaction(database) {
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
                                    accountName = row[Accounts.name]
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
        val normalizedSymbol = symbol.trim().uppercase()
        val holdingId = transaction(database) {
            val existing = Holdings.selectAll()
                .where { (Holdings.accountId eq accountId.toInt()) and (Holdings.symbol eq normalizedSymbol) }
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
                    it[Holdings.accountId] = accountId.toInt()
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
            if (paidFromCash) insertBuyDebit(accountId.toInt(), normalizedSymbol, costBasis, acquiredDate)
            id.toLong()
        }
        notifyLotsChanged()
        notifyHoldingsChanged()
        if (paidFromCash) onCashChanged()
        holdingId
    }

    override suspend fun updateHolding(holding: Holding): Unit = withContext(ioDispatcher) {
        transaction(database) {
            Holdings.update({ Holdings.id eq holding.id.toInt() }) {
                it[symbol] = holding.symbol
                it[name] = holding.name
                // Shares and cost basis are derived from the lots; writing the caller's copy would
                // roll back lot changes made since it was read (TODO 0.40).
            }
        }
        notifyHoldingsChanged()
    }

    override suspend fun deleteHolding(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            // Delete related records first to avoid FK constraint violations
            HoldingSnapshots.deleteWhere { HoldingSnapshots.holdingId eq id.toInt() }
            HoldingLots.deleteWhere { HoldingLots.holdingId eq id.toInt() }
            DividendEvents.deleteWhere { DividendEvents.holdingId eq id.toInt() }
            // Then delete the holding
            Holdings.deleteWhere { Holdings.id eq id.toInt() }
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
            }[HoldingLots.id].value.toLong()

            recalculateHoldingTotals(lot.holdingId.toInt())
            if (paidFromCash) {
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
        transaction(database) {
            HoldingLots.update({ HoldingLots.id eq lot.id.toInt() }) {
                it[acquiredDate] = lot.acquiredDate
                it[purpose] = lot.purpose
                it[shares] = lot.shares
                it[costBasis] = lot.costBasis
                it[notes] = lot.notes
            }
            recalculateHoldingTotals(lot.holdingId.toInt())
        }
        notifyLotsChanged()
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
        // One row per symbol per local day: the 15-minute auto-refresh overwrites today's price
        // instead of adding ~96 rows/day, and the previous row is then the prior day's close,
        // which is what "day change" compares against (H10).
        val tz = TimeZone.currentSystemDefault()
        val dayStart = Instant.fromEpochMilliseconds(date).toLocalDateTime(tz).date.atStartOfDayIn(tz).toEpochMilliseconds()
        transaction(database) {
            // Insert or update security price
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
            notes = this[HoldingLots.notes]
        )
    }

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
            it[purpose] = "Migrated lot"
            it[shares] = sharesValue
            it[costBasis] = costBasisValue
            it[notes] = "Auto-created from legacy holding data"
        }
        recalculateHoldingTotals(holdingId)
    }

    /**
     * The cash side of a purchase paid from the investment account: a "Buy SYMBOL" debit of the
     * cost, dated the acquired date and filed under the TRANSFER-type category so it is neither
     * income nor expense. Call inside the transaction that writes the lot (TODO 0.4).
     */
    private fun insertBuyDebit(accountId: Int, symbol: String, cost: Long, date: Long) {
        val now = Clock.System.now().toEpochMilliseconds()
        val category = transferCategoryId()
        Transactions.insert {
            it[Transactions.accountId] = accountId
            it[Transactions.date] = date
            it[Transactions.amount] = -cost
            it[Transactions.categoryId] = category
            it[Transactions.memo] = "Buy $symbol"
            it[Transactions.transactionType] = "BUY"
            it[Transactions.createdAt] = now
            it[Transactions.updatedAt] = now
        }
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
}
