package com.financeapp.ui.investments

import androidx.compose.ui.test.onAllNodesWithTag
import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.PortfolioSnapshots
import com.financeapp.domain.model.DividendEvent
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.After
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

/** HoldingDetailScreen driven by a real HoldingDetailViewModel over H2 and a mocked Yahoo. */
class HoldingDetailScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val env = InvestmentUiTestEnv()
    private val vms = mutableListOf<HoldingDetailViewModel>()
    private val day = 86_400_000L
    private var backPresses = 0

    @After
    fun tearDown() {
        vms.forEach { it.onDispose() }
        env.close()
    }

    /**
     * Shows the screen once the view model's first load has finished. The load is staged (the
     * holding, then its performance, then the chart), and the title appears after the first stage,
     * so waiting for the title alone would race the rest. The view model runs on the UI thread, as
     * in the app (TODO 0.72), so the stages interleave with frames.
     */
    private fun show(holdingId: Long) {
        val vm = env.holdingDetailViewModel(holdingId).also { vms += it }
        val deadline = System.currentTimeMillis() + UI_WAIT_MS
        while (!(vm.error.value != null || (vm.holding.value != null && vm.chartData.value != null && !vm.isLoading.value))) {
            check(System.currentTimeMillis() < deadline) { "view model did not finish loading" }
            Thread.sleep(10)
        }
        compose.setContent { MaterialTheme { HoldingDetailScreen(vm, onNavigateBack = { backPresses++ }) } }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Lazy items below the viewport aren't composed; scroll in small steps until [text] is shown, then let it settle. */
    private fun scrollUntilShown(text: String) {
        compose.waitUntil(UI_WAIT_MS) {
            if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) true
            else {
                compose.onNode(androidx.compose.ui.test.hasScrollAction())
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 150f) }
                false
            }
        }
        compose.waitForIdle()
    }

    /** [text] is on screen (it may repeat: the lots card restates the totals). */
    private fun seen(text: String) =
        kotlin.test.assertTrue(compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty(), "missing: $text")

    /** VTI: 4 shares bought for $800, priced $225 yesterday and [today] now. */
    private fun vti(today: Long = 250_00L): Long = runBlocking {
        val now = System.currentTimeMillis()
        val id = env.purchase(env.account(), "VTI", shares = 4.0, cost = 800_00L, name = "Vanguard Total")
        env.investments.updatePrice("VTI", 225_00L, now - day)
        env.investments.updatePrice("VTI", today, now)
        id
    }

    @Test
    fun summaryShowsValueGainPriceAndTodaysChange() {
        show(vti())

        waitForText("Vanguard Total")
        seen("VTI")
        seen("$1,000.00")   // 4 x $250
        seen("$200.00")     // against $800 cost
        seen("+25.00%")
        seen("4.0000")
        seen("$800.00")
        seen("$250.00")
        seen("$100.00")     // 4 x ($250 - $225)
        seen("(+11.11%)")
    }

@Test
    fun aManualPriceIsLabelledAndUseQuotesAgainSwitchesBackToQuotes() {
        val id = vti()
        runBlocking { env.investments.setManualPrice("VTI", 240_00L, System.currentTimeMillis()) }
        env.quotes["VTI"] = "260.00"
        show(id)

        waitForText("Manual price")
        seen("$240.00")
        compose.onNodeWithText("Use quotes again").performClick()

        waitForText("$260.00")
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Manual price").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Use quotes again").assertDoesNotExist()
        assertEquals(emptySet(), runBlocking { env.investments.getManuallyPricedSymbols() })
    }

    @Test
    fun aQuotedPriceHasNoManualLabel() {
        show(vti())

        waitForText("Vanguard Total")
        compose.onNodeWithText("Manual price").assertDoesNotExist()
        compose.onNodeWithText("Use quotes again").assertDoesNotExist()
    }

    @Test
    fun aLossKeepsItsMinusSign() {
        show(vti(today = 150_00L))

        waitForText("Vanguard Total")
        compose.onNodeWithText("-$200.00").assertExists()
    }

    @Test
    fun lotsCardSummarizesLotsAndOpensTheManager() {
        show(vti())

        waitForText("1 tracked")
        compose.onNodeWithText("Unrealized Gain").assertExists()
        compose.onNodeWithText("Manage").performClick()

        compose.onNodeWithText("Lots · VTI").assertExists()
    }

    @Test
    fun onlyThreeLotsAreShownWithACountOfTheRest() {
        val id = vti()
        val account = runBlocking { env.investments.getHoldingById(id)!!.accountId }
        repeat(3) { env.purchase(account, "VTI", shares = 1.0, cost = 1_00L) }
        show(id)

        waitForText("4 tracked")
        compose.onNodeWithText("+1 more lots").assertExists()
    }

    @Test
    fun anUnpricedHoldingSaysItsLotsCannotBeValued() {
        show(env.purchase(env.account(), "NEWCO", shares = 2.0, cost = 100_00L))

        waitForText("Price data unavailable for current lots.")
    }

    @Test
    fun anUnpricedHoldingIsTitledWithItsSymbol() {
        show(env.purchase(env.account(), "NEWCO", shares = 2.0, cost = 100_00L))

        waitForText("Price data unavailable for current lots.")
        compose.onNodeWithText("NEWCO").assertExists()
    }

    @Test
    fun dividendsAreTotalledAndListed() {
        val id = vti()
        val jan2 = LocalDateTime(2025, 1, 2, 12, 0).toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
        runBlocking {
            env.performance.recordDividend(DividendEvent(holdingId = id, symbol = "VTI", paymentDate = jan2, amount = 12_34L, perShare = 3_08L, shares = 4.0))
            env.performance.recordDividend(DividendEvent(holdingId = id, symbol = "VTI", paymentDate = jan2 - day, amount = 5_66L, perShare = 1_41L, shares = 4.0, isReinvested = true))
        }
        show(id)

        waitForText("Vanguard Total")
        scrollUntilShown("Dividends")
        compose.onNodeWithText("$18.00").assertExists()
        compose.onNodeWithText("JAN 2, 2025").assertExists()
        compose.onNodeWithText("$3.08 per share").assertExists()
        compose.onNodeWithContentDescription("Reinvested").assertExists()
    }

    @Test
    fun choosingALongerRangeShowsOlderHistory() {
        val id = vti()
        transaction(env.database) {
            val snap = PortfolioSnapshots.insertAndGetId {
                it[date] = System.currentTimeMillis() - 100 * day
                it[totalValue] = 0L; it[totalCostBasis] = 0L; it[totalGainLoss] = 0L
            }
            HoldingSnapshots.insert {
                it[portfolioSnapshotId] = snap; it[holdingId] = id.toInt(); it[symbol] = "VTI"
                it[shares] = 4.0; it[costBasis] = 800_00L; it[marketValue] = 700_00L; it[price] = 175_00L
            }
        }
        show(id)
        waitForText("Vanguard Total")
        scrollUntilShown("No data available for this time range")

        compose.onNodeWithText("6M").performClick()

        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("holdingChart").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("data points", substring = true).assertDoesNotExist()
    }

    @Test
    fun aLongDividendHistoryCanBeShownInFull() {
        val id = vti()
        val first = LocalDateTime(2025, 1, 2, 12, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        runBlocking {
            repeat(7) {
                env.performance.recordDividend(DividendEvent(holdingId = id, symbol = "VTI", paymentDate = first + it * day, amount = 1_00L, perShare = 25L, shares = 4.0))
            }
        }
        show(id)
        waitForText("Vanguard Total")

        scrollUntilShown("Show all 7")
        compose.onNodeWithText("JAN 2, 2025").assertDoesNotExist()
        // The button can sit just below the window, where a mouse click wouldn't land.
        compose.onNodeWithText("Show all 7")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)

        scrollUntilShown("JAN 2, 2025")
        scrollUntilShown("Show fewer")
    }

    @Test
    fun aFailedRefreshShowsADismissableError() {
        val id = vti() // no quote configured: Yahoo answers 404
        show(id)
        waitForText("Vanguard Total")

        compose.onNodeWithContentDescription("Refresh").performClick()
        compose.waitUntil(UI_WAIT_MS) { vms.single().error.value != null }
        scrollUntilShown(vms.single().error.value!!)
        compose.onNodeWithContentDescription("Dismiss").performClick()

        compose.waitUntil(UI_WAIT_MS) { vms.single().error.value == null }
    }

    @Test
    fun backNavigates() {
        show(vti())

        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backPresses)
    }
}
