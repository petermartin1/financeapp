package com.financeapp.domain.service

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.*
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * When the scheduled snapshots fire. Expected delays are worked out by hand from a fixed local
 * "now" (dates chosen away from DST changes), in milliseconds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SnapshotSchedulerTimingTest {
    private val tz = TimeZone.currentSystemDefault()
    private val scopes = mutableListOf<CoroutineScope>()
    private val hour = 3_600_000L
    private val day = 24 * hour

    @AfterTest
    fun tearDown() = scopes.forEach { it.cancel() }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Instant = LocalDateTime(y, mo, d, h, mi).toInstant(tz)

    private fun schedulerAt(now: Instant, repo: PerformanceRepository = RecordingPerformanceRepository()) =
        SnapshotScheduler(repo, now = { now })

    // 2026-06-10 is a Wednesday.
    private val wednesdayMorning = at(2026, 6, 10, 10, 0)

    @Test
    fun `daily delay runs to today's target hour when it hasn't passed`() {
        assertEquals(5 * hour + 30 * 60_000L, schedulerAt(at(2026, 6, 10, 10, 30)).calculateDelayUntilTime(16))
    }

    @Test
    fun `daily delay at exactly the target hour waits for tomorrow`() {
        assertEquals(day, schedulerAt(at(2026, 6, 10, 16, 0)).calculateDelayUntilTime(16))
    }

    @Test
    fun `daily delay for midnight crosses into the next day`() {
        assertEquals(45 * 60_000L, schedulerAt(at(2026, 6, 10, 23, 15)).calculateDelayUntilTime(0))
    }

    @Test
    fun `weekly delay to a later weekday this week`() {
        // Wed 10:00 -> Fri 16:00
        assertEquals(2 * day + 6 * hour, schedulerAt(wednesdayMorning).calculateDelayUntilWeeklyTime(5, 16))
    }

    @Test
    fun `weekly delay on the target day before the hour is today`() {
        assertEquals(6 * hour, schedulerAt(wednesdayMorning).calculateDelayUntilWeeklyTime(3, 16))
    }

    @Test
    fun `weekly delay on the target day after the hour is next week`() {
        // Wed 17:00 -> next Wed 16:00
        assertEquals(6 * day + 23 * hour, schedulerAt(at(2026, 6, 10, 17, 0)).calculateDelayUntilWeeklyTime(3, 16))
    }

    @Test
    fun `weekly delay to an earlier weekday wraps to next week`() {
        // Wed 10:00 -> Mon 16:00
        assertEquals(5 * day + 6 * hour, schedulerAt(wednesdayMorning).calculateDelayUntilWeeklyTime(1, 16))
    }

    @Test
    fun `weekly day numbers outside 1 to 7 are clamped instead of crashing`() {
        val scheduler = schedulerAt(wednesdayMorning)
        assertEquals(4 * day + 6 * hour, scheduler.calculateDelayUntilWeeklyTime(9, 16)) // -> Sunday
        assertEquals(5 * day + 6 * hour, scheduler.calculateDelayUntilWeeklyTime(0, 16)) // -> Monday
    }

    @Test
    fun `monthly delay to a later day this month`() {
        assertEquals(5 * day + 6 * hour, schedulerAt(wednesdayMorning).calculateDelayUntilMonthlyTime(15, 16))
    }

    @Test
    fun `monthly delay on the target day before the hour is today`() {
        assertEquals(6 * hour, schedulerAt(at(2026, 6, 15, 10, 0)).calculateDelayUntilMonthlyTime(15, 16))
    }

    @Test
    fun `monthly day 31 in a 30-day month fires on the 30th`() {
        assertEquals(20 * day + 6 * hour, schedulerAt(wednesdayMorning).calculateDelayUntilMonthlyTime(31, 16))
    }

    @Test
    fun `monthly day 31 after it fired on the 30th moves to the 31st of the next month`() {
        // Jun 30 17:00 -> Jul 31 16:00
        assertEquals(30 * day + 23 * hour, schedulerAt(at(2026, 6, 30, 17, 0)).calculateDelayUntilMonthlyTime(31, 16))
    }

    @Test
    fun `monthly delay to an earlier day moves to next month`() {
        // Jun 10 10:00 -> Jul 5 16:00
        assertEquals(25 * day + 6 * hour, schedulerAt(wednesdayMorning).calculateDelayUntilMonthlyTime(5, 16))
    }

    @Test
    fun `monthly delay in December rolls into January of the next year`() {
        // 2026-12-20 10:00 -> 2027-01-01 16:00
        assertEquals(12 * day + 6 * hour, schedulerAt(at(2026, 12, 20, 10, 0)).calculateDelayUntilMonthlyTime(1, 16))
    }

    @Test
    fun `monthly day 31 in a leap February fires on the 29th`() {
        assertEquals(19 * day + 6 * hour, schedulerAt(at(2028, 2, 10, 10, 0)).calculateDelayUntilMonthlyTime(31, 16))
    }

    @Test
    fun `monthly day 31 in a common February fires on the 28th`() {
        assertEquals(18 * day + 6 * hour, schedulerAt(at(2027, 2, 10, 10, 0)).calculateDelayUntilMonthlyTime(31, 16))
    }

    // --- The scheduling loops, on virtual time ---

    private fun TestScope.loopScheduler(now: Instant, repo: RecordingPerformanceRepository): SnapshotScheduler {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also { scopes += it }
        return SnapshotScheduler(repo, scope, now = { now })
    }

    @Test
    fun `daily snapshots take one at launch and another at the target hour`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scheduler = loopScheduler(at(2026, 6, 10, 10, 30), repo)

        scheduler.startDailySnapshots(hourOfDay = 16)
        runCurrent()
        assertEquals(listOf(SnapshotType.DAILY), repo.created, "launch catch-up snapshot")

        advanceTimeBy(5 * hour + 30 * 60_000L - 1)
        runCurrent()
        assertEquals(1, repo.created.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(SnapshotType.DAILY, SnapshotType.DAILY), repo.created)
        scheduler.stopDailySnapshots()
    }

    @Test
    fun `stopping daily snapshots prevents the scheduled one`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scheduler = loopScheduler(at(2026, 6, 10, 10, 30), repo)
        scheduler.startDailySnapshots(hourOfDay = 16)
        runCurrent()

        scheduler.stopDailySnapshots()
        advanceTimeBy(2 * day)
        runCurrent()

        assertEquals(1, repo.created.size)
    }

    @Test
    fun `weekly snapshots fire on the target weekday as WEEKLY`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scheduler = loopScheduler(wednesdayMorning, repo)

        scheduler.startWeeklySnapshots(dayOfWeek = 5, hourOfDay = 16)
        advanceTimeBy(2 * day + 6 * hour - 1)
        runCurrent()
        assertTrue(repo.created.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(SnapshotType.WEEKLY), repo.created)
        scheduler.stopWeeklySnapshots()
    }

    @Test
    fun `monthly snapshots fire on the target day as MONTHLY`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scheduler = loopScheduler(wednesdayMorning, repo)

        scheduler.startMonthlySnapshots(dayOfMonth = 15, hourOfDay = 16)
        advanceTimeBy(5 * day + 6 * hour)
        runCurrent()

        assertEquals(listOf(SnapshotType.MONTHLY), repo.created)
        scheduler.stopMonthlySnapshots()
    }

    @Test
    fun `shutdown stops every schedule`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scheduler = loopScheduler(wednesdayMorning, repo)
        scheduler.startDailySnapshots(16)
        scheduler.startWeeklySnapshots(5, 16)
        scheduler.startMonthlySnapshots(15, 16)
        runCurrent()
        val atLaunch = repo.created.size

        scheduler.shutdown()
        advanceTimeBy(40 * day)
        runCurrent()

        assertEquals(atLaunch, repo.created.size)
    }

    // --- createSnapshot ---

    @Test
    fun `createSnapshot returns the new id and records when it ran`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scheduler = schedulerAt(wednesdayMorning, repo)

        val result = scheduler.createSnapshot(SnapshotType.MONTHLY)

        assertEquals(1L, result.getOrThrow())
        assertEquals(listOf(SnapshotType.MONTHLY), repo.created)
        assertEquals(wednesdayMorning.toEpochMilliseconds(), scheduler.lastSnapshotTime.value)
        assertFalse(scheduler.isCreatingSnapshot.value)
    }

    @Test
    fun `a snapshot requested while one is being created is refused`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repo = RecordingPerformanceRepository(gate = gate)
        val scheduler = schedulerAt(wednesdayMorning, repo)

        val first = async(start = CoroutineStart.UNDISPATCHED) { scheduler.createSnapshot() }
        assertTrue(scheduler.isCreatingSnapshot.value)
        val second = scheduler.createSnapshot()

        assertEquals("Snapshot creation already in progress", second.exceptionOrNull()?.message)
        gate.complete(Unit)
        assertTrue(first.await().isSuccess)
        assertEquals(1, repo.created.size)
    }

    @Test
    fun `a failed snapshot reports the error and releases the lock`() = runTest {
        val repo = RecordingPerformanceRepository(failWith = IllegalStateException("disk full"))
        val scheduler = schedulerAt(wednesdayMorning, repo)

        assertEquals("disk full", scheduler.createSnapshot().exceptionOrNull()?.message)
        assertFalse(scheduler.isCreatingSnapshot.value)
        assertEquals(null, scheduler.lastSnapshotTime.value)
        assertEquals("disk full", scheduler.createSnapshot().exceptionOrNull()?.message, "not 'already in progress'")
    }

    @Test
    fun `cleanup reports a repository failure`() = runTest {
        val repo = RecordingPerformanceRepository(failWith = IllegalStateException("locked"))

        assertEquals("locked", schedulerAt(wednesdayMorning, repo).cleanupOldSnapshots().exceptionOrNull()?.message)
    }

    // --- cleanupOldSnapshots against the real repository ---

    @Test
    fun `cleanup deletes snapshots older than the window with their holding rows and keeps the boundary`() = runTest {
        val db = createTestDatabase()
        try {
            val investments = InvestmentRepositoryImpl(db, UnconfinedTestDispatcher())
            val performance = PerformanceRepositoryImpl(db, investments, NoQuotes)
            val now = wednesdayMorning.toEpochMilliseconds()
            val holdingId = transaction(db) {
                Holdings.insertAndGetId {
                    it[accountId] = db.insertAccountRow().toInt()
                    it[symbol] = "VTI"
                    it[name] = null
                    it[shares] = 1.0
                    it[costBasis] = 100L
                }.value
            }
            fun snapshot(date: Long) = transaction(db) {
                val id = PortfolioSnapshots.insertAndGetId {
                    it[PortfolioSnapshots.date] = date
                    it[totalValue] = 1L; it[totalCostBasis] = 1L; it[totalGainLoss] = 0L
                    it[snapshotType] = "DAILY"
                }
                HoldingSnapshots.insert {
                    it[portfolioSnapshotId] = id
                    it[HoldingSnapshots.holdingId] = holdingId
                    it[symbol] = "VTI"; it[shares] = 1.0; it[costBasis] = 1L; it[marketValue] = 1L; it[price] = 1L
                }
            }
            snapshot(now - 365 * day - 1) // just outside the window
            snapshot(now - 365 * day)     // exactly on the cutoff: kept
            snapshot(now - 10 * day)

            val result = SnapshotScheduler(performance, now = { wednesdayMorning }).cleanupOldSnapshots(daysToKeep = 365)

            assertTrue(result.isSuccess)
            val remaining = transaction(db) { PortfolioSnapshots.selectAll().map { it[PortfolioSnapshots.date] }.sorted() }
            assertEquals(listOf(now - 365 * day, now - 10 * day), remaining)
            assertEquals(2L, transaction(db) { HoldingSnapshots.selectAll().count() })
        } finally {
            db.clearAllTables()
        }
    }

    private object NoQuotes : QuoteRepository {
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = emptyMap()
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> = Result.success(emptyList())
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    /** Records snapshot requests; optionally blocks on [gate] or fails with [failWith]. */
    private class RecordingPerformanceRepository(
        private val gate: CompletableDeferred<Unit>? = null,
        private val failWith: Exception? = null
    ) : PerformanceRepository {
        val created = mutableListOf<SnapshotType>()

        override suspend fun createPortfolioSnapshot(snapshotType: SnapshotType): Long {
            gate?.await()
            failWith?.let { throw it }
            created += snapshotType
            return created.size.toLong()
        }
        override suspend fun deleteSnapshotsBefore(date: Long) { failWith?.let { throw it } }
        override suspend fun getLatestPortfolioSnapshot(): PortfolioSnapshot? = null
        override fun getPortfolioSnapshots(startDate: Long, endDate: Long): Flow<List<PortfolioSnapshot>> = flowOf(emptyList())
        override suspend fun createHoldingSnapshots(snapshotType: SnapshotType) {}
        override fun getHoldingSnapshots(holdingId: Long, startDate: Long, endDate: Long): Flow<List<HoldingSnapshot>> = flowOf(emptyList())
        override suspend fun getHoldingSnapshotsForDate(date: Long): List<HoldingSnapshot> = emptyList()
        override suspend fun calculatePerformanceMetrics(timeRange: TimeRange): PerformanceMetrics? = null
        override fun getAllHoldingPerformance(): Flow<List<HoldingPerformance>> = flowOf(emptyList())
        override suspend fun getHoldingPerformance(holdingId: Long): HoldingPerformance? = null
        override suspend fun getPerformanceSummary(): PerformanceSummary = PerformanceSummary(0, 0, 0, 0.0, 0, 0.0, null, null, emptyList())
        override suspend fun getPerformanceChartData(timeRange: TimeRange): PerformanceChartData = PerformanceChartData(timeRange, emptyList())
        override suspend fun getHoldingChartData(holdingId: Long, timeRange: TimeRange): PerformanceChartData = PerformanceChartData(timeRange, emptyList())
        override suspend fun recordDividend(dividend: DividendEvent): Long = 0
        override fun getHoldingDividends(holdingId: Long): Flow<List<DividendEvent>> = flowOf(emptyList())
        override fun getDividends(startDate: Long, endDate: Long): Flow<List<DividendEvent>> = flowOf(emptyList())
        override suspend fun getTotalDividends(holdingId: Long): Long = 0
    }

    @Test
    fun `waking after sleeping through the target hour takes the snapshot right away`() = runTest {
        val repo = RecordingPerformanceRepository()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also { scopes += it }
        var now = at(2026, 6, 10, 10, 30)
        val scheduler = SnapshotScheduler(repo, scope, now = { now })
        scheduler.startDailySnapshots(hourOfDay = 16)
        runCurrent()
        assertEquals(1, repo.created.size)

        // The laptop slept overnight: the clock moved on, the timer didn't.
        now = at(2026, 6, 11, 9, 0)
        advanceTimeBy(2 * 60_000L)
        runCurrent()

        assertEquals(2, repo.created.size)
        scheduler.stopDailySnapshots()
    }
}
