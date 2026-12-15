package com.financeapp.ui.investments

import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.PerformanceMetrics
import com.financeapp.domain.model.PerformanceSummary
import com.financeapp.domain.model.TimeRange
import com.financeapp.domain.repository.PerformanceRepository
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.After
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Performance tab driven by a real PerformanceTabViewModel over H2. */
class PerformanceTabContentUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val env = InvestmentUiTestEnv()
    private val vms = mutableListOf<PerformanceTabViewModel>()
    private val day = 86_400_000L

    @After
    fun tearDown() {
        vms.forEach { it.onDispose() }
        env.close()
    }

    /**
     * Shows the tab once the view model's initial load has finished (and [ready] holds), so the
     * first composition already has the data and the assertions don't race the load.
     */
    private fun show(
        repo: PerformanceRepository = env.performance,
        ready: (PerformanceTabViewModel) -> Boolean = { true }
    ): PerformanceTabViewModel {
        val vm = env.performanceViewModel(repo).also { vms += it }
        val deadline = System.currentTimeMillis() + UI_WAIT_MS
        while (!(vm.chartData.value != null || vm.error.value != null) || !ready(vm)) {
            check(System.currentTimeMillis() < deadline) { "view model did not finish loading" }
            Thread.sleep(10)
        }
        compose.setContent { MaterialTheme { PerformanceTabContent(vm) } }
        return vm
    }

    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Lazy items below the viewport aren't composed; step through the list until [text] is shown. */
    private fun scrollUntilShown(text: String) {
        compose.waitUntil(UI_WAIT_MS) {
            if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) true
            else {
                compose.onNode(androidx.compose.ui.test.hasScrollAction())
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 150f) }
                false
            }
        }
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun snapshotDaysAgo(days: Long, value: Long, cost: Long) = transaction(env.database) {
        PortfolioSnapshots.insert {
            it[date] = System.currentTimeMillis() - days * day
            it[totalValue] = value; it[totalCostBasis] = cost; it[totalGainLoss] = value - cost
            it[snapshotType] = "DAILY"
        }
    }

    /** AAA: 10 sh, cost $1,000, $100 -> $110. BBB: 5 sh, cost $1,000, $200 -> $190. */
    private fun twoHoldings() = runBlocking {
        val now = System.currentTimeMillis()
        val account = env.account()
        env.purchase(account, "AAA", shares = 10.0, cost = 1_000_00L, name = "Alpha")
        env.purchase(account, "BBB", shares = 5.0, cost = 1_000_00L, name = "Beta")
        env.investments.updatePrice("AAA", 100_00L, now - day)
        env.investments.updatePrice("AAA", 110_00L, now)
        env.investments.updatePrice("BBB", 200_00L, now - day)
        env.investments.updatePrice("BBB", 190_00L, now)
    }

    @Test
    fun summaryShowsTotalsAndTodaysChange() {
        twoHoldings()
        show()

        waitForText("Portfolio Summary")
        compose.onNodeWithText("$2,050.00").assertExists()
        compose.onNodeWithText("$2,000.00").assertExists()
        assertEquals(2, count("+2.50%")) // total gain % and day %
        assertEquals(2, count("$50.00")) // total gain and day change
    }

    @Test
    fun bestAndWorstPerformersAndEveryHoldingAreListed() {
        twoHoldings()
        show { it.allHoldingPerformance.value.size == 2 }

        waitForText("Portfolio Summary")
        scrollUntilShown("AAA - Alpha")
        compose.onNodeWithText("BBB - Beta").assertExists()
        assertTrue(count("-$50.00") >= 1, "BBB's loss keeps its sign")
        assertTrue(count("-5.00%") >= 1)
        scrollUntilShown("53.7% of portfolio")
        compose.onNodeWithText("10.0000 shares @ $110.00").assertExists()
        compose.onNodeWithText("46.3% of portfolio").assertExists()
    }

    @Test
    fun metricsForTheSelectedRangeAreShown() {
        snapshotDaysAgo(10, 1_000_00L, 1_000_00L)
        snapshotDaysAgo(1, 1_100_00L, 1_000_00L)
        show()

        waitForText("Performance Metrics")
        waitForText("+10.00%")
        compose.onNodeWithText("$100.00").assertExists()   // total return
        compose.onNodeWithText("10.00%").assertExists()    // time-weighted
        compose.onNodeWithText("$1,100.00").assertExists() // high water mark
        compose.onNodeWithText("$1,000.00").assertExists() // low water mark
        compose.onNodeWithText("0.00%").assertExists()     // one period: no volatility
        assertEquals(2, vms.single().chartData.value!!.dataPoints.size)
    }

    @Test
    fun anEmptyChartCardSaysThereIsNoData() {
        compose.setContent {
            MaterialTheme { PerformanceChartCard(com.financeapp.domain.model.PerformanceChartData(TimeRange.ONE_WEEK, emptyList())) }
        }

        compose.onNodeWithText("No data for selected time range").assertExists()
    }

    @Test
    fun aChartCardWithPointsDrawsTheChartInsteadOfTheEmptyMessage() {
        compose.setContent {
            MaterialTheme {
                PerformanceChartCard(
                    com.financeapp.domain.model.PerformanceChartData(
                        TimeRange.ONE_WEEK,
                        listOf(com.financeapp.domain.model.PerformanceDataPoint(System.currentTimeMillis(), 100_00L, 0L, 0.0))
                    )
                )
            }
        }

        compose.onNodeWithText("Performance Chart").assertExists()
        compose.onNodeWithText("No data for selected time range").assertDoesNotExist()
    }

    @Test
    fun withNoSnapshotsTheRangeSaysThereIsNoData() {
        show()

        waitForText("No data for selected time range")
        compose.onNodeWithText("Performance Chart").assertDoesNotExist()
    }

    @Test
    fun choosingALongerRangeShowsItsReturn() {
        snapshotDaysAgo(100, 500_00L, 500_00L)
        snapshotDaysAgo(1, 600_00L, 500_00L)
        val vm = show()
        waitForText("Performance Metrics")

        compose.onNodeWithText("1Y").performClick()

        waitForText("+20.00%")
        compose.onNodeWithText("$100.00").assertExists()
        assertEquals(TimeRange.ONE_YEAR, vm.selectedTimeRange.value)
    }

    @Test
    fun refreshingStampsTheLastUpdatedTime() {
        twoHoldings()
        env.quotes["AAA"] = "120.00"
        env.quotes["BBB"] = "190.00"
        show()
        waitForText("Refresh")

        compose.onNodeWithText("Refresh").performClick()

        compose.waitUntil(UI_WAIT_MS) {
            compose.onAllNodes(hasText("Last updated: ", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        val label = compose.onAllNodes(hasText("Last updated: ", substring = true)).fetchSemanticsNodes().single()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        assertEquals(true, Regex("Last updated: [0-2]\\d:[0-5]\\d").matches(label), label)
        waitForText("$2,150.00") // 10 x $120 + 5 x $190
    }

    @Test
    fun whenTheSummaryCannotLoadCreateSnapshotRecoversTheTab() {
        twoHoldings()
        var failing = true
        val repo = object : PerformanceRepository by env.performance {
            override suspend fun getPerformanceSummary(): PerformanceSummary =
                if (failing) throw IllegalStateException("not ready") else env.performance.getPerformanceSummary()
        }
        show(repo)

        waitForText("No Performance Data")
        failing = false
        compose.onNodeWithText("Create Snapshot").performClick()

        waitForText("Portfolio Summary")
        assertEquals(1L, transaction(env.database) { PortfolioSnapshots.selectAll().count() })
    }

    /**
     * TODO 0.72: the tab's LazyColumn picks its items from several view-model flows. In the app
     * the view model runs on Dispatchers.Main (the Swing event thread), so every Compose state
     * write lands on the thread that measures. The test's composition dispatcher is unconfined:
     * a collector resumes on whichever thread emitted, so if the view model ran on its own thread
     * the item count could change while the UI thread was measuring the list ("Index 3, size 3").
     */
    @Test
    fun theTabsComposeStateIsOnlyWrittenOnTheUiThread() {
        twoHoldings()
        var failing = true
        val repo = object : PerformanceRepository by env.performance {
            override suspend fun getPerformanceSummary(): PerformanceSummary =
                if (failing) throw IllegalStateException("not ready") else env.performance.getPerformanceSummary()
        }
        // The test thread drives frames synchronously (it waits while the UI thread renders), so
        // its writes can't overlap a measure; any other thread's can.
        val testThread = Thread.currentThread()
        val offUiThread = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val observer = androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver {
            val thread = Thread.currentThread()
            if (!javax.swing.SwingUtilities.isEventDispatchThread() && thread != testThread) offUiThread += thread.name.substringBefore(" @")
        }
        try {
            show(repo)
            waitForText("No Performance Data")
            failing = false
            compose.onNodeWithText("Create Snapshot").performClick()
            waitForText("Portfolio Summary")
            compose.waitUntil(UI_WAIT_MS) { vms.single().chartData.value != null && !vms.single().isLoading.value }
            compose.waitForIdle()
        } finally {
            observer.dispose()
        }

        assertEquals(emptyList(), offUiThread.distinct(), "Compose state written off the UI thread")
    }

    @Test
    fun aRangeErrorIsShownAndCanBeDismissed() {
        // No holdings, so the error card is near the top rather than below the holdings list.
        val repo = object : PerformanceRepository by env.performance {
            override suspend fun calculatePerformanceMetrics(timeRange: TimeRange): PerformanceMetrics? =
                throw IllegalStateException("metrics unavailable")
        }
        show(repo) { it.error.value != null }

        waitForText("Portfolio Summary")
        scrollUntilShown("metrics unavailable")
        compose.waitForIdle() // let the swipe's fling settle, or the click only stops the fling
        compose.onNodeWithContentDescription("Dismiss").performClick()

        compose.waitUntil(UI_WAIT_MS) { vms.single().error.value == null && count("metrics unavailable") == 0 }
    }
}
