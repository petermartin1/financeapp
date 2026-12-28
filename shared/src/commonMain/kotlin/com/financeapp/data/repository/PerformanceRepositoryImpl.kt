package com.financeapp.data.repository

import com.financeapp.db.schema.*
import com.financeapp.domain.model.*
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.repository.QuoteRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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

/** Share counts are doubles; differences smaller than this are rounding noise. */
private const val SHARE_EPSILON = 1e-9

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
            Triple(holding, price, wash[holding.id] ?: 0L)
        }
        // Kept so net worth history can count them at cost, as today's net worth does.
        val pricedIds = holdingsWithPrices.map { it.first.id }.toSet()
        // An open short sale counts as a negative holding: its value is what is owed, its cost what it was sold for (TODO 3.7).
        val (pricedShorts, unpricedShorts) = investmentRepository.getShortPositions().first().partition { it.currentPrice != null }
        val unpricedCost = holdings.filter { it.id !in pricedIds }.sumOf { it.costBasis } - unpricedShorts.sumOf { it.proceeds }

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
                it[unpricedCostBasis] = unpricedCost
            }

            // Create holding snapshots and calculate totals
            holdingsWithPrices.forEach { (holding, currentPrice, washAdjustment) ->
                // The cost recorded is the tax basis, wash-sale adjustment included (TODO 3.6).
                val costBasisValue = holding.costBasis + washAdjustment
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
                    it[HoldingSnapshots.washAdjustment] = washAdjustment
                }
            }

            for (position in pricedShorts) for (short in position.shortSales) {
                val owed = kotlin.math.round(short.shares * position.currentPrice!!).toLong()
                totalValue -= owed
                totalCostBasis -= short.proceeds
                HoldingSnapshots.insert {
                    it[portfolioSnapshotId] = snapshotId
                    it[shortSaleId] = short.id.toInt()
                    it[symbol] = short.symbol
                    it[shares] = -short.shares
                    it[costBasis] = -short.proceeds
                    it[marketValue] = -owed
                    it[price] = position.currentPrice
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
                        row.toPortfolioSnapshot()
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
                    row.toPortfolioSnapshot()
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
                .selectAll().where { (PortfolioSnapshots.date eq date) and HoldingSnapshots.shortSaleId.isNull() }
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
                    row.toPortfolioSnapshot()
                }

            if (snapshots.isEmpty()) return@transaction null

            val startSnapshot = snapshots.first()
            val endSnapshot = snapshots.last()

            // Each holding's position in each snapshot, keyed by holding id, and each open short sale's by its id negated.
            val holdingsBySnapshot: Map<Long, Map<Long, Position>> = HoldingSnapshots
                .selectAll()
                .where {
                    (HoldingSnapshots.portfolioSnapshotId inList snapshots.map { it.id.toInt() }) and
                        (HoldingSnapshots.holdingId.isNotNull() or HoldingSnapshots.shortSaleId.isNotNull())
                }
                .groupBy { it[HoldingSnapshots.portfolioSnapshotId].value.toLong() }
                .mapValues { (_, rows) ->
                    rows.associate {
                        (it[HoldingSnapshots.holdingId]?.value?.toLong() ?: -it[HoldingSnapshots.shortSaleId]!!.toLong()) to Position(
                            shares = it[HoldingSnapshots.shares],
                            value = it[HoldingSnapshots.marketValue],
                            cost = it[HoldingSnapshots.costBasis] - (it[HoldingSnapshots.washAdjustment] ?: 0L),
                            price = it[HoldingSnapshots.price]
                        )
                    }
                }
            val sales = recordedSales(startSnapshot.date, endSnapshot.date)
            // A short sale no longer in a snapshot was covered, unless it was undone.
            val shortIds = ShortSales.select(ShortSales.id).map { -it[ShortSales.id].value.toLong() }.toSet()

            // Each snapshot-to-snapshot period's market gain (cents) and the value it was earned on.
            // Only holdings present at both ends count: a position entered or deleted between
            // snapshots is a flow, not performance (TODO 0.5). Within a holding, purchases count at
            // cost and sales at their proceeds (H10, see [marketGain]). Snapshots without per-holding
            // rows (older data) fall back to the portfolio totals.
            val periods = snapshots.zipWithNext { a, b ->
                val before = holdingsBySnapshot[a.id]
                val coveredSince = before.orEmpty().keys.filter { it in shortIds && it !in holdingsBySnapshot[b.id].orEmpty() }
                    .associateWith { Position(shares = 0.0, value = 0L, cost = 0L, price = 0L) }
                val after = if (coveredSince.isEmpty()) holdingsBySnapshot[b.id] else holdingsBySnapshot[b.id].orEmpty() + coveredSince
                if (before != null && after != null) {
                    val common = before.keys intersect after.keys
                    val gain = common.sumOf { id ->
                        val sold = sales[id].orEmpty().filter { it.recordedAt > a.date && it.recordedAt <= b.date }
                        marketGain(before.getValue(id), after.getValue(id), sold)
                    }
                    // A short earns on what it owes, so it adds to the base rather than shrinking it.
                    gain to common.sumOf { kotlin.math.abs(before.getValue(it).value) }
                } else {
                    val costChange = b.totalCostBasis - a.totalCostBasis
                    // Cost that left took its share of the value with it, not just what was paid.
                    val flow = if (costChange < 0 && a.totalCostBasis > 0) {
                        kotlin.math.round(costChange.toDouble() * a.totalValue / a.totalCostBasis).toLong()
                    } else costChange
                    (b.totalValue - a.totalValue - flow) to a.totalValue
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

    /** A holding in one snapshot. [cost] is what was paid, without any wash-sale adjustment. */
    private class Position(val shares: Double, val value: Long, val cost: Long, val price: Long)

    private class RecordedSale(val recordedAt: Long, val shares: Double, val cost: Long, val proceeds: Long)

    /** Sales entered after [from] and up to [to], by the holding they came from. Call inside a transaction. */
    private fun recordedSales(from: Long, to: Long): Map<Long, List<RecordedSale>> {
        val holdingIds = Holdings.selectAll().associate {
            (it[Holdings.accountId].value to it[Holdings.symbol]) to it[Holdings.id].value.toLong()
        }
        return LotSales.selectAll()
            .where { (LotSales.recordedAt greater from) and (LotSales.recordedAt lessEq to) }
            .mapNotNull { row ->
                val id = holdingIds[row[LotSales.accountId].value to row[LotSales.symbol]] ?: return@mapNotNull null
                id to RecordedSale(row[LotSales.recordedAt]!!, row[LotSales.shares], row[LotSales.costBasis], row[LotSales.proceeds])
            }
            .plus(recordedCovers(from, to))
            .plus(returnsAboveCost(from, to, holdingIds))
            .groupBy({ it.first }, { it.second })
    }

    /** Covers entered after [from] and up to [to], as sales of the negative position of the short sale they covered. */
    private fun recordedCovers(from: Long, to: Long): List<Pair<Long, RecordedSale>> = OtherGains.selectAll()
        .where { (OtherGains.kind eq OtherGainKind.COVER.name) and (OtherGains.recordedAt greater from) and (OtherGains.recordedAt lessEq to) }
        .map {
            -it[OtherGains.sourceId].toLong() to
                RecordedSale(it[OtherGains.recordedAt], -it[OtherGains.shares], -it[OtherGains.proceeds], -it[OtherGains.costBasis])
        }

    /** What returns of capital paid above cost: money the holding brought in without lowering its shares or cost. */
    private fun returnsAboveCost(from: Long, to: Long, holdingIds: Map<Pair<Int, String>, Long>): List<Pair<Long, RecordedSale>> = OtherGains.selectAll()
        .where { (OtherGains.kind eq OtherGainKind.RETOFCAP.name) and (OtherGains.recordedAt greater from) and (OtherGains.recordedAt lessEq to) }
        .mapNotNull {
            val id = holdingIds[it[OtherGains.accountId].value to it[OtherGains.symbol]] ?: return@mapNotNull null
            id to RecordedSale(it[OtherGains.recordedAt], shares = 0.0, cost = 0L, proceeds = it[OtherGains.proceeds])
        }

    /**
     * What the market did to a holding between two snapshots, in cents: the change in value, plus the
     * proceeds of the sales entered between them, less the cost added. A split changes neither value
     * nor cost, so it is no gain. Shares that left with no such sale (moved out, removed by hand, or
     * sold before sale times were kept) leave at the later snapshot's price.
     */
    private fun marketGain(before: Position, after: Position, sold: List<RecordedSale>): Long {
        val costAdded = after.cost - before.cost + sold.sumOf { it.cost }
        val sharesAdded = after.shares - before.shares + sold.sumOf { it.shares }
        val added = if (costAdded < 0 && sharesAdded < -SHARE_EPSILON) {
            kotlin.math.round(sharesAdded * after.price).toLong()
        } else costAdded
        return after.value - before.value + sold.sumOf { it.proceeds } - added
    }

    private fun ResultRow.toPortfolioSnapshot() = PortfolioSnapshot(
        id = this[PortfolioSnapshots.id].value.toLong(),
        date = this[PortfolioSnapshots.date],
        totalValue = this[PortfolioSnapshots.totalValue],
        totalCostBasis = this[PortfolioSnapshots.totalCostBasis],
        totalGainLoss = this[PortfolioSnapshots.totalGainLoss],
        snapshotType = SnapshotType.valueOf(this[PortfolioSnapshots.snapshotType]),
        unpricedCostBasis = this[PortfolioSnapshots.unpricedCostBasis]
    )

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

    /** Holdings with shares left and a known latest price (the only ones that can be valued). */
    private suspend fun pricedHoldings(holdings: List<Holding>? = null): List<Holding> {
        val allHoldings = holdings ?: investmentRepository.getAllHoldings()
        return allHoldings.filter { it.shares > SHARE_EPSILON && investmentRepository.getLatestPrice(it.symbol) != null }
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

        // What is owed on short sales comes off, and a falling price is their gain (TODO 3.7).
        val shorts = investmentRepository.getShortPositions().first().filter { it.currentPrice != null }
        val owed = shorts.sumOf { it.marketValue ?: 0L }
        val soldShortFor = shorts.sumOf { it.proceeds }
        val shortDayChange = shorts.sumOf { short ->
            val previous = previousCloseFor(short.symbol, investmentRepository.getLatestPrice(short.symbol)) ?: short.currentPrice!!
            kotlin.math.round(short.shares * (previous - short.currentPrice!!)).toLong()
        }

        val totalValue = holdingPerformances.sumOf { it.currentValue } - owed
        val totalCostBasis = holdingPerformances.sumOf { it.costBasis }
        val totalGainLoss = totalValue - totalCostBasis + soldShortFor
        val totalGainLossPercent = if (totalCostBasis + soldShortFor > 0) {
            (totalGainLoss.toDouble() / (totalCostBasis + soldShortFor).toDouble()) * 100.0
        } else {
            0.0
        }

        val dayChange = holdingPerformances.sumOf { it.dayChange } + shortDayChange
        // Measured against everything that moved, held or owed.
        val previousValue = totalValue + 2 * owed - (dayChange - 2 * shortDayChange)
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
