package com.financeapp.data.repository

import com.financeapp.db.schema.*
import com.financeapp.domain.model.*
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.repository.QuoteRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.math.pow
import kotlin.math.sqrt

/** Longest gap between two stored prices that can still be consecutive sessions (Fri to Tue after a holiday). */
private const val MAX_PREVIOUS_SESSION_GAP_MS = 4 * 24 * 60 * 60 * 1000L

/**
 * Implementation of PerformanceRepository using Exposed ORM
 */
class PerformanceRepositoryImpl(
    private val database: Database,
    private val investmentRepository: InvestmentRepository,
    private val quoteRepository: QuoteRepository
) : PerformanceRepository {

    override fun observeChanges(): Flow<Unit> = investmentRepository.observeChanges()

    override suspend fun createPortfolioSnapshot(snapshotType: SnapshotType): Long = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()

        // Get all current holdings with their current prices (BEFORE transaction).
        // Only holdings with a known price are valued: recording a missing price as
        // $0 would permanently corrupt the snapshot history (fake -100% positions),
        // so unpriced holdings are excluded from this snapshot.
        val holdings = investmentRepository.getAllHoldings()
        val wash = investmentRepository.getHoldingWashAdjustments()
        val holdingsWithPrices = holdings.mapNotNull { holding ->
            val price = investmentRepository.getLatestPrice(holding.symbol)?.price
                ?: return@mapNotNull null
            // The cost recorded is the tax basis, wash-sale adjustment included (TODO 3.6).
            Triple(holding, price, holding.costBasis + (wash[holding.id] ?: 0L))
        }

        var totalValue = 0L
        var totalCostBasis = 0L

        transaction(database) {
            // Create portfolio snapshot
            val snapshotId = PortfolioSnapshots.insertAndGetId {
                it[date] = now
                it[PortfolioSnapshots.snapshotType] = snapshotType.name
                it[PortfolioSnapshots.totalValue] = 0L // Will update after calculating
                it[PortfolioSnapshots.totalCostBasis] = 0L
                it[PortfolioSnapshots.totalGainLoss] = 0L
            }

            // Create holding snapshots and calculate totals
            holdingsWithPrices.forEach { (holding, currentPrice, costBasisValue) ->
                val marketValue = kotlin.math.round(holding.shares * currentPrice).toLong()

                totalValue += marketValue
                totalCostBasis += costBasisValue

                HoldingSnapshots.insert {
                    it[portfolioSnapshotId] = snapshotId
                    it[holdingId] = holding.id.toInt()
                    it[symbol] = holding.symbol
                    it[shares] = holding.shares
                    it[costBasis] = costBasisValue
                    it[HoldingSnapshots.marketValue] = marketValue
                    it[price] = currentPrice
                }
            }

            // Update portfolio snapshot totals
            PortfolioSnapshots.update({ PortfolioSnapshots.id eq snapshotId }) {
                it[PortfolioSnapshots.totalValue] = totalValue
                it[PortfolioSnapshots.totalCostBasis] = totalCostBasis
                it[PortfolioSnapshots.totalGainLoss] = totalValue - totalCostBasis
            }

            snapshotId.value.toLong()
        }
    }

    override fun getPortfolioSnapshots(startDate: Long, endDate: Long): Flow<List<PortfolioSnapshot>> = flow {
        val snapshots = withContext(Dispatchers.IO) {
            transaction(database) {
                PortfolioSnapshots
                    .selectAll().where { (PortfolioSnapshots.date greaterEq startDate) and (PortfolioSnapshots.date lessEq endDate) }
                    .orderBy(PortfolioSnapshots.date to SortOrder.ASC)
                    .map { row ->
                        PortfolioSnapshot(
                            id = row[PortfolioSnapshots.id].value.toLong(),
                            date = row[PortfolioSnapshots.date],
                            totalValue = row[PortfolioSnapshots.totalValue],
                            totalCostBasis = row[PortfolioSnapshots.totalCostBasis],
                            totalGainLoss = row[PortfolioSnapshots.totalGainLoss],
                            snapshotType = SnapshotType.valueOf(row[PortfolioSnapshots.snapshotType])
                        )
                    }
            }
        }
        emit(snapshots)
    }

    override suspend fun getLatestPortfolioSnapshot(): PortfolioSnapshot? = withContext(Dispatchers.IO) {
        transaction(database) {
            PortfolioSnapshots
                .selectAll()
                .orderBy(PortfolioSnapshots.date to SortOrder.DESC)
                .limit(1)
                .singleOrNull()
                ?.let { row ->
                    PortfolioSnapshot(
                        id = row[PortfolioSnapshots.id].value.toLong(),
                        date = row[PortfolioSnapshots.date],
                        totalValue = row[PortfolioSnapshots.totalValue],
                        totalCostBasis = row[PortfolioSnapshots.totalCostBasis],
                        totalGainLoss = row[PortfolioSnapshots.totalGainLoss],
                        snapshotType = SnapshotType.valueOf(row[PortfolioSnapshots.snapshotType])
                    )
                }
        }
    }

    override suspend fun deleteSnapshotsBefore(date: Long): Unit = withContext(Dispatchers.IO) {
        transaction(database) {
            val snapshotIds = PortfolioSnapshots
                .selectAll().where { PortfolioSnapshots.date less date }
                .map { it[PortfolioSnapshots.id] }

            if (snapshotIds.isNotEmpty()) {
                HoldingSnapshots.deleteWhere { portfolioSnapshotId inList snapshotIds.map { it.value } }
            }
            PortfolioSnapshots.deleteWhere { PortfolioSnapshots.date less date }
        }
    }

    override suspend fun createHoldingSnapshots(snapshotType: SnapshotType) {
        createPortfolioSnapshot(snapshotType)
    }

    override fun getHoldingSnapshots(holdingId: Long, startDate: Long, endDate: Long): Flow<List<HoldingSnapshot>> = flow {
        val snapshots = withContext(Dispatchers.IO) {
            transaction(database) {
                (HoldingSnapshots innerJoin PortfolioSnapshots)
                    .selectAll().where {
                        (HoldingSnapshots.holdingId eq holdingId.toInt()) and
                        (PortfolioSnapshots.date greaterEq startDate) and
                        (PortfolioSnapshots.date lessEq endDate)
                    }
                    .orderBy(PortfolioSnapshots.date to SortOrder.ASC)
                    .map { row ->
                        val costBasis = row[HoldingSnapshots.costBasis]
                        val marketValue = row[HoldingSnapshots.marketValue]
                        HoldingSnapshot(
                            id = row[HoldingSnapshots.id].value.toLong(),
                            holdingId = holdingId,
                            date = row[PortfolioSnapshots.date],
                            quantity = row[HoldingSnapshots.shares],
                            price = row[HoldingSnapshots.price],
                            value = marketValue,
                            costBasis = costBasis,
                            gainLoss = marketValue - costBasis,
                            snapshotType = SnapshotType.valueOf(row[PortfolioSnapshots.snapshotType])
                        )
                    }
            }
        }
        emit(snapshots)
    }

    override suspend fun getHoldingSnapshotsForDate(date: Long): List<HoldingSnapshot> = withContext(Dispatchers.IO) {
        transaction(database) {
            (HoldingSnapshots innerJoin PortfolioSnapshots)
                .selectAll().where { PortfolioSnapshots.date eq date }
                .map { row ->
                    val costBasis = row[HoldingSnapshots.costBasis]
                    val marketValue = row[HoldingSnapshots.marketValue]
                    HoldingSnapshot(
                        id = row[HoldingSnapshots.id].value.toLong(),
                        holdingId = row[HoldingSnapshots.holdingId]?.value?.toLong() ?: 0L,
                        date = row[PortfolioSnapshots.date],
                        quantity = row[HoldingSnapshots.shares],
                        price = row[HoldingSnapshots.price],
                        value = marketValue,
                        costBasis = costBasis,
                        gainLoss = marketValue - costBasis,
                        snapshotType = SnapshotType.valueOf(row[PortfolioSnapshots.snapshotType])
                    )
                }
        }
    }

    override suspend fun calculatePerformanceMetrics(timeRange: TimeRange): PerformanceMetrics? = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        val startDate = if (timeRange == TimeRange.ALL_TIME) {
            0L
        } else {
            now - (timeRange.days * 24 * 60 * 60 * 1000L)
        }

        transaction(database) {
            val snapshots = PortfolioSnapshots
                .selectAll().where { (PortfolioSnapshots.date greaterEq startDate) and (PortfolioSnapshots.date lessEq now) }
                .orderBy(PortfolioSnapshots.date to SortOrder.ASC)
                .map { row ->
                    PortfolioSnapshot(
                        id = row[PortfolioSnapshots.id].value.toLong(),
                        date = row[PortfolioSnapshots.date],
                        totalValue = row[PortfolioSnapshots.totalValue],
                        totalCostBasis = row[PortfolioSnapshots.totalCostBasis],
                        totalGainLoss = row[PortfolioSnapshots.totalGainLoss],
                        snapshotType = SnapshotType.valueOf(row[PortfolioSnapshots.snapshotType])
                    )
                }

            if (snapshots.isEmpty()) return@transaction null

            val startSnapshot = snapshots.first()
            val endSnapshot = snapshots.last()

            // Per-holding (value, cost) in each snapshot, keyed by holding id.
            val holdingsBySnapshot: Map<Long, Map<Long, Pair<Long, Long>>> = HoldingSnapshots
                .selectAll()
                .where {
                    (HoldingSnapshots.portfolioSnapshotId inList snapshots.map { it.id.toInt() }) and
                        HoldingSnapshots.holdingId.isNotNull()
                }
                .groupBy { it[HoldingSnapshots.portfolioSnapshotId].value.toLong() }
                .mapValues { (_, rows) ->
                    rows.associate {
                        it[HoldingSnapshots.holdingId]!!.value.toLong() to
                            (it[HoldingSnapshots.marketValue] to it[HoldingSnapshots.costBasis])
                    }
                }

            // Each snapshot-to-snapshot period's market gain (cents) and the value it was earned on.
            // Only holdings present at both ends count: a position entered or deleted between
            // snapshots is a flow, not performance (TODO 0.5). Within a holding, the change in cost
            // basis is a contribution or withdrawal, not a gain (H10). Snapshots without per-holding
            // rows (older data) fall back to the portfolio totals.
            val periods = snapshots.zipWithNext { a, b ->
                val before = holdingsBySnapshot[a.id]
                val after = holdingsBySnapshot[b.id]
                if (before != null && after != null) {
                    val common = before.keys intersect after.keys
                    val gain = common.sumOf { id ->
                        val (v0, c0) = before.getValue(id)
                        val (v1, c1) = after.getValue(id)
                        (v1 - v0) - (c1 - c0)
                    }
                    gain to common.sumOf { before.getValue(it).first }
                } else {
                    val gain = (b.totalValue - a.totalValue) - (b.totalCostBasis - a.totalCostBasis)
                    gain to a.totalValue
                }
            }
            val periodReturns = periods.map { (gain, base) ->
                if (base > 0) gain.toDouble() / base.toDouble() else 0.0
            }
            // Chaining the period returns gives a time-weighted return.
            val timeWeighted = periodReturns.fold(1.0) { acc, r -> acc * (1.0 + r) } - 1.0

            // Gain from market movement over the window, in cents (flows excluded).
            val totalReturn = periods.sumOf { it.first }
            val totalReturnPercent = timeWeighted * 100.0

            // Annualize only over at least a year; extrapolating a few days to a yearly rate
            // produces absurd figures, so shorter windows show the period return.
            val days = (endSnapshot.date - startSnapshot.date) / (24 * 60 * 60 * 1000L)
            val timeWeightedReturn = if (days >= 365 && 1.0 + timeWeighted > 0) {
                ((1.0 + timeWeighted).pow(365.0 / days) - 1.0) * 100.0
            } else {
                totalReturnPercent
            }

            // Calculate high and low water marks
            val highWaterMark = snapshots.maxOf { it.totalValue }
            val lowWaterMark = snapshots.minOf { it.totalValue }

            // Volatility: standard deviation of the flow-adjusted period returns
            val volatility = if (periodReturns.isNotEmpty()) {
                val mean = periodReturns.average()
                val variance = periodReturns.map { (it - mean).pow(2) }.average()
                sqrt(variance) * 100.0
            } else {
                0.0
            }

            PerformanceMetrics(
                timeRange = timeRange,
                startValue = startSnapshot.totalValue,
                endValue = endSnapshot.totalValue,
                totalReturn = totalReturn,
                totalReturnPercent = totalReturnPercent,
                timeWeightedReturn = timeWeightedReturn,
                highWaterMark = highWaterMark,
                lowWaterMark = lowWaterMark,
                volatility = volatility
            )
        }
    }

    override fun getAllHoldingPerformance(): Flow<List<HoldingPerformance>> = flow {
        // Holdings without a known price cannot be valued; including them would report a
        // fake -100% loss and skew allocation, so they are excluded from the performance tab.
        val holdings = pricedHoldings()
        val totalPortfolioValue = computeTotalPortfolioValue(holdings)
        val wash = investmentRepository.getHoldingWashAdjustments()
        val performances = holdings.map { holding ->
            calculateHoldingPerformance(holding, totalPortfolioValue, wash[holding.id] ?: 0L)
        }
        emit(performances)
    }

    override suspend fun getHoldingPerformance(holdingId: Long): HoldingPerformance? = withContext(Dispatchers.IO) {
        val holding = investmentRepository.getHoldingById(holdingId) ?: return@withContext null
        // No price means no valuation — surface null rather than a fabricated $0 position.
        if (investmentRepository.getLatestPrice(holding.symbol) == null) return@withContext null
        val totalPortfolioValue = computeTotalPortfolioValue()
        val wash = investmentRepository.getHoldingWashAdjustments()
        calculateHoldingPerformance(holding, totalPortfolioValue, wash[holding.id] ?: 0L)
    }

    /** Current holdings that have a known latest price (the only ones that can be valued). */
    private suspend fun pricedHoldings(holdings: List<Holding>? = null): List<Holding> {
        val allHoldings = holdings ?: investmentRepository.getAllHoldings()
        return allHoldings.filter { investmentRepository.getLatestPrice(it.symbol) != null }
    }

    private suspend fun computeTotalPortfolioValue(holdings: List<Holding>? = null): Long {
        val allHoldings = holdings ?: pricedHoldings()
        return allHoldings.sumOf { h ->
            val price = investmentRepository.getLatestPrice(h.symbol)?.price ?: return@sumOf 0L
            kotlin.math.round(h.shares * price).toLong()
        }
    }

    /**
     * The price "today's change" is measured against: the quote source's previous close when
     * stored. Otherwise (a manual price) the prior stored day's price, but only if it is recent
     * enough to plausibly be the previous session (covers a weekend plus a holiday); a week-old
     * price would report a week's move as today's. Null means no change can be shown.
     */
    private suspend fun previousCloseFor(symbol: String, latest: SecurityPrice?): Long? {
        latest ?: return null
        latest.previousClose?.let { return it }
        val prior = investmentRepository.getPriceHistory(symbol, 2).getOrNull(1) ?: return null
        return prior.price.takeIf { latest.date - prior.date <= MAX_PREVIOUS_SESSION_GAP_MS }
    }

    /** [washSaleAdjustment] is added to the holding's cost so gain is measured from its tax basis (TODO 3.6). */
    private suspend fun calculateHoldingPerformance(
        holding: Holding,
        totalPortfolioValue: Long,
        washSaleAdjustment: Long = 0L
    ): HoldingPerformance {
        val quote = investmentRepository.getLatestPrice(holding.symbol)
        val currentPrice = quote?.price ?: 0L
        val previousPrice = previousCloseFor(holding.symbol, quote) ?: currentPrice

        val currentValue = kotlin.math.round(holding.shares * currentPrice).toLong()
        val costBasisTotal = holding.costBasis + washSaleAdjustment
        val gainLoss = currentValue - costBasisTotal
        val gainLossPercent = if (costBasisTotal > 0) {
            (gainLoss.toDouble() / costBasisTotal.toDouble()) * 100.0
        } else {
            0.0
        }

        val dayChange = kotlin.math.round(holding.shares * (currentPrice - previousPrice)).toLong()
        val dayChangePercent = if (previousPrice > 0) {
            ((currentPrice - previousPrice).toDouble() / previousPrice.toDouble()) * 100.0
        } else {
            0.0
        }

        val allocation = if (totalPortfolioValue > 0) {
            (currentValue.toDouble() / totalPortfolioValue.toDouble()) * 100.0
        } else {
            0.0
        }

        return HoldingPerformance(
            holdingId = holding.id,
            symbol = holding.symbol,
            name = holding.name ?: "",
            quantity = holding.shares,
            costBasis = costBasisTotal,
            currentPrice = currentPrice,
            currentValue = currentValue,
            gainLoss = gainLoss,
            gainLossPercent = gainLossPercent,
            dayChange = dayChange,
            dayChangePercent = dayChangePercent,
            allocation = allocation
        )
    }

    override suspend fun getPerformanceSummary(): PerformanceSummary = withContext(Dispatchers.IO) {
        val holdings = pricedHoldings()
        val totalPortfolioValue = computeTotalPortfolioValue(holdings)
        val wash = investmentRepository.getHoldingWashAdjustments()
        val holdingPerformances = holdings.map { calculateHoldingPerformance(it, totalPortfolioValue, wash[it.id] ?: 0L) }

        val totalValue = holdingPerformances.sumOf { it.currentValue }
        val totalCostBasis = holdingPerformances.sumOf { it.costBasis }
        val totalGainLoss = totalValue - totalCostBasis
        val totalGainLossPercent = if (totalCostBasis > 0) {
            (totalGainLoss.toDouble() / totalCostBasis.toDouble()) * 100.0
        } else {
            0.0
        }

        val dayChange = holdingPerformances.sumOf { it.dayChange }
        val previousValue = totalValue - dayChange
        val dayChangePercent = if (previousValue > 0) {
            (dayChange.toDouble() / previousValue.toDouble()) * 100.0
        } else {
            0.0
        }

        val bestPerformer = holdingPerformances.maxByOrNull { it.gainLossPercent }
        val worstPerformer = holdingPerformances.minByOrNull { it.gainLossPercent }
        val topHoldings = holdingPerformances.sortedByDescending { it.allocation }.take(5)

        PerformanceSummary(
            totalValue = totalValue,
            totalCostBasis = totalCostBasis,
            totalGainLoss = totalGainLoss,
            totalGainLossPercent = totalGainLossPercent,
            dayChange = dayChange,
            dayChangePercent = dayChangePercent,
            bestPerformer = bestPerformer,
            worstPerformer = worstPerformer,
            topHoldings = topHoldings
        )
    }

    override suspend fun getPerformanceChartData(timeRange: TimeRange): PerformanceChartData = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        val startDate = if (timeRange == TimeRange.ALL_TIME) {
            0L
        } else {
            now - (timeRange.days * 24 * 60 * 60 * 1000L)
        }

        transaction(database) {
            val rows = PortfolioSnapshots
                .selectAll().where { (PortfolioSnapshots.date greaterEq startDate) and (PortfolioSnapshots.date lessEq now) }
                .orderBy(PortfolioSnapshots.date to SortOrder.ASC)
                .toList()

            val snapshots = rows.map { row ->
                val value = row[PortfolioSnapshots.totalValue]
                val costBasis = row[PortfolioSnapshots.totalCostBasis]

                val gainLoss = value - costBasis
                val gainLossPercent = if (costBasis > 0) {
                    (gainLoss.toDouble() / costBasis.toDouble()) * 100.0
                } else {
                    0.0
                }

                PerformanceDataPoint(
                    date = row[PortfolioSnapshots.date],
                    value = value,
                    gainLoss = gainLoss,
                    gainLossPercent = gainLossPercent
                )
            }

            PerformanceChartData(
                timeRange = timeRange,
                dataPoints = snapshots
            )
        }
    }

    override suspend fun getHoldingChartData(holdingId: Long, timeRange: TimeRange): PerformanceChartData = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        val startDate = if (timeRange == TimeRange.ALL_TIME) {
            0L
        } else {
            now - (timeRange.days * 24 * 60 * 60 * 1000L)
        }

        transaction(database) {
            val rows = (HoldingSnapshots innerJoin PortfolioSnapshots)
                .selectAll().where {
                    (HoldingSnapshots.holdingId eq holdingId.toInt()) and
                    (PortfolioSnapshots.date greaterEq startDate) and
                    (PortfolioSnapshots.date lessEq now)
                }
                .orderBy(PortfolioSnapshots.date to SortOrder.ASC)
                .toList()

            val snapshots = rows.map { row ->
                val value = row[HoldingSnapshots.marketValue]
                // Gain/loss is always measured against the holding's cost basis, not the
                // previous snapshot's value (which would report period-over-period change
                // mislabeled as total gain/loss).
                val costBasis = row[HoldingSnapshots.costBasis]

                val gainLoss = value - costBasis
                val gainLossPercent = if (costBasis > 0) {
                    (gainLoss.toDouble() / costBasis.toDouble()) * 100.0
                } else {
                    0.0
                }

                PerformanceDataPoint(
                    date = row[PortfolioSnapshots.date],
                    value = value,
                    gainLoss = gainLoss,
                    gainLossPercent = gainLossPercent
                )
            }

            PerformanceChartData(
                timeRange = timeRange,
                dataPoints = snapshots
            )
        }
    }

    override suspend fun recordDividend(dividend: DividendEvent): Long = withContext(Dispatchers.IO) {
        // A reinvested dividend buys additional shares at the latest known price. Without a
        // price we cannot determine the share count, so we record the event only rather than
        // fabricating a position. (Fetched before the transaction since it suspends.)
        val reinvestPrice = if (dividend.isReinvested) {
            investmentRepository.getLatestPrice(dividend.symbol)?.price
        } else null

        val holdingId = dividend.holdingId.toInt()
        val (eventId, reinvested) = transaction(database) {
            val insertedId = DividendEvents.insertAndGetId {
                it[DividendEvents.holdingId] = holdingId
                it[symbol] = dividend.symbol
                it[paymentDate] = dividend.paymentDate
                it[amount] = dividend.amount
                it[perShare] = dividend.perShare
                it[shares] = dividend.shares
                it[isReinvested] = dividend.isReinvested
            }.value.toLong()

            if (dividend.isReinvested && reinvestPrice != null && reinvestPrice > 0) {
                val newShares = dividend.amount.toDouble() / reinvestPrice.toDouble()
                val holdingRow = Holdings.selectAll()
                    .where { Holdings.id eq holdingId }
                    .singleOrNull()
                if (holdingRow != null) {
                    Holdings.update({ Holdings.id eq holdingId }) {
                        it[shares] = holdingRow[Holdings.shares] + newShares
                        it[costBasis] = holdingRow[Holdings.costBasis] + dividend.amount
                    }
                    // If the position is tracked as lots, append a matching lot so the lot
                    // totals stay equal to the holding — otherwise a later recalculation
                    // from lots would silently drop the reinvested shares.
                    val hasLots = HoldingLots.selectAll()
                        .where { HoldingLots.holdingId eq holdingId }
                        .limit(1)
                        .any()
                    if (hasLots) {
                        HoldingLots.insert {
                            it[HoldingLots.holdingId] = holdingId
                            it[acquiredDate] = dividend.paymentDate
                            it[purpose] = "Dividend reinvestment"
                            it[shares] = newShares
                            it[costBasis] = dividend.amount
                            it[notes] = null
                        }
                    }
                    return@transaction insertedId to true
                }
            }
            insertedId to false
        }

        if (reinvested) investmentRepository.notifyHoldingsChanged()
        eventId
    }

    override fun getHoldingDividends(holdingId: Long): Flow<List<DividendEvent>> = flow {
        val dividends = withContext(Dispatchers.IO) {
            transaction(database) {
                DividendEvents
                    .selectAll().where { DividendEvents.holdingId eq holdingId.toInt() }
                    .orderBy(DividendEvents.paymentDate to SortOrder.DESC)
                    .map { row ->
                        DividendEvent(
                            id = row[DividendEvents.id].value.toLong(),
                            holdingId = row[DividendEvents.holdingId].value.toLong(),
                            symbol = row[DividendEvents.symbol],
                            paymentDate = row[DividendEvents.paymentDate],
                            amount = row[DividendEvents.amount],
                            perShare = row[DividendEvents.perShare],
                            shares = row[DividendEvents.shares],
                            isReinvested = row[DividendEvents.isReinvested]
                        )
                    }
            }
        }
        emit(dividends)
    }

    override fun getDividends(startDate: Long, endDate: Long): Flow<List<DividendEvent>> = flow {
        val dividends = withContext(Dispatchers.IO) {
            transaction(database) {
                DividendEvents
                    .selectAll().where { (DividendEvents.paymentDate greaterEq startDate) and (DividendEvents.paymentDate lessEq endDate) }
                    .orderBy(DividendEvents.paymentDate to SortOrder.DESC)
                    .map { row ->
                        DividendEvent(
                            id = row[DividendEvents.id].value.toLong(),
                            holdingId = row[DividendEvents.holdingId].value.toLong(),
                            symbol = row[DividendEvents.symbol],
                            paymentDate = row[DividendEvents.paymentDate],
                            amount = row[DividendEvents.amount],
                            perShare = row[DividendEvents.perShare],
                            shares = row[DividendEvents.shares],
                            isReinvested = row[DividendEvents.isReinvested]
                        )
                    }
            }
        }
        emit(dividends)
    }

    override suspend fun getTotalDividends(holdingId: Long): Long = withContext(Dispatchers.IO) {
        transaction(database) {
            DividendEvents
                .select(DividendEvents.amount.sum())
                .where { DividendEvents.holdingId eq holdingId.toInt() }
                .singleOrNull()
                ?.get(DividendEvents.amount.sum()) ?: 0L
        }
    }
}
