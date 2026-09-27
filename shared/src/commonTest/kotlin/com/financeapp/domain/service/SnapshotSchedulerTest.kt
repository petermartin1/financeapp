package com.financeapp.domain.service

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The daily snapshot only fired if the app happened to be open at 4 PM, so a desktop app that is
 * opened in the morning and closed by afternoon never built performance history (M19).
 */
class SnapshotSchedulerTest {
    private lateinit var database: Database
    private lateinit var performance: PerformanceRepositoryImpl
    private val tz = TimeZone.currentSystemDefault()
    private val morning = LocalDateTime(2026, 9, 26, 9, 0).toInstant(tz)

    private class NoQuotes : QuoteRepository {
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = emptyMap()
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> =
            Result.failure(UnsupportedOperationException())
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        performance = PerformanceRepositoryImpl(database, InvestmentRepositoryImpl(database, UnconfinedTestDispatcher()), NoQuotes())
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    private fun snapshotCount() = transaction(database) { PortfolioSnapshots.selectAll().count() }

    private fun insertSnapshotAt(at: LocalDateTime) = transaction(database) {
        PortfolioSnapshots.insert {
            it[date] = at.toInstant(tz).toEpochMilliseconds()
            it[totalValue] = 0
            it[totalCostBasis] = 0
            it[totalGainLoss] = 0
            it[snapshotType] = "DAILY"
        }
    }

    private fun scheduler() = SnapshotScheduler(performance, now = { morning })

    @Test
    fun `a launch with no snapshot today takes one immediately`() = runBlocking {
        insertSnapshotAt(LocalDateTime(2026, 9, 25, 16, 0)) // yesterday's close

        scheduler().ensureTodaySnapshot()

        assertEquals(2L, snapshotCount())
    }

    @Test
    fun `a launch that already has today's snapshot does not add another`() = runBlocking {
        insertSnapshotAt(LocalDateTime(2026, 9, 26, 8, 0))

        scheduler().ensureTodaySnapshot()

        assertEquals(1L, snapshotCount())
    }

    @Test
    fun `the very first launch takes a snapshot`() = runBlocking {
        scheduler().ensureTodaySnapshot()

        assertEquals(1L, snapshotCount())
    }
}
