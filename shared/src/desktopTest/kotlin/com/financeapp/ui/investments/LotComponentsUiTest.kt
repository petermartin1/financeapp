package com.financeapp.ui.investments

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.LotAnalytics
import com.financeapp.domain.model.LotSale
import androidx.compose.ui.test.assertIsSelected
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class LotComponentsUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val tz = TimeZone.currentSystemDefault()
    private val leapDay = LocalDateTime(2024, 2, 29, 0, 0).toInstant(tz).toEpochMilliseconds()

    private fun lot(id: Long = 7, shares: Double = 2.0, cost: Long = 150_00L, purpose: String? = "Roth", notes: String? = null) =
        HoldingLot(id = id, holdingId = 1, acquiredDate = leapDay, purpose = purpose, shares = shares, costBasis = cost, notes = notes)

    private val vti = Holding(id = 1, accountId = 1, symbol = "VTI", name = "Total Market", shares = 2.0, costBasis = 150_00L)

    // --- LotRow ---

    @Test
    fun lotRowShowsDateSharesCostAndASignedGain() {
        compose.setContent {
            MaterialTheme { LotRow(LotAnalytics(lot(), 200_00L, 50_00L, 33.333), onEdit = {}, onDelete = {}) }
        }

        compose.onNodeWithText("February 29, 2024").assertExists()
        compose.onNodeWithText("Roth").assertExists()
        compose.onNodeWithText("2.0000").assertExists()
        compose.onNodeWithText("$150.00").assertExists()
        compose.onNodeWithText("$200.00").assertExists()
        compose.onNodeWithText("+$50.00 +33.33%").assertExists()
    }

    @Test
    fun lotRowWithAWashSaleAdjustmentShowsTheAdjustedBasisAndWhy() {
        val adjusted = LotAnalytics(
            lot(cost = 800_00L, shares = 10.0), 900_00L, -100_00L, -10.0,
            washSaleAdjustment = 200_00L, washHoldingStart = LocalDate(2025, 1, 11)
        )
        compose.setContent { MaterialTheme { LotRow(adjusted, onEdit = {}, onDelete = {}) } }

        compose.onNodeWithText("$1,000.00").assertExists()
        compose.onNodeWithText("Includes $200.00 wash-sale adjustment; holding period from January 11, 2025").assertExists()
        compose.onNodeWithText("-$100.00 -10.00%").assertExists()
    }

    @Test
    fun lotRowWithoutAnAdjustmentSaysNothingAboutWashSales() {
        compose.setContent { MaterialTheme { LotRow(LotAnalytics(lot(), 200_00L, 50_00L, 33.333), onEdit = {}, onDelete = {}) } }
        compose.onAllNodesWithText("wash-sale", substring = true).assertCountEquals(0)
    }

    // --- purchase date unknown (TODO 0.44b) ---

    @Test
    fun lotRowWithAnUnknownPurchaseDateSaysSoAndAsksForTheDate() {
        compose.setContent {
            MaterialTheme { LotRow(LotAnalytics(lot().copy(dateUnknown = true), null, null, null), onEdit = {}, onDelete = {}) }
        }

        compose.onNodeWithText("Purchase date unknown").assertExists()
        compose.onNodeWithText(LOT_DATE_UNKNOWN_PROMPT).assertExists()
    }

    @Test
    fun lotRowWithAKnownDateSaysNothingAboutIt() {
        compose.setContent { MaterialTheme { LotRow(LotAnalytics(lot(), null, null, null), onEdit = {}, onDelete = {}) } }

        compose.onAllNodesWithText("Purchase date unknown", substring = true).assertCountEquals(0)
    }

    @Test
    fun editingAnUnknownDateLotExplainsThatSavingConfirmsTheDate() {
        showManager(listOf(LotAnalytics(lot(id = 42).copy(dateUnknown = true), null, null, null)))

        compose.onNodeWithContentDescription("Edit lot").performClick()

        compose.onNodeWithText(LOT_EDITOR_DATE_UNKNOWN_WARNING).assertExists()
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(true, calls.single().startsWith("update 42 "))
    }

    @Test
    fun editingAKnownDateLotShowsNoDateWarning() {
        showManager(listOf(LotAnalytics(lot(id = 42), null, null, null)))

        compose.onNodeWithContentDescription("Edit lot").performClick()

        compose.onNodeWithText(LOT_EDITOR_DATE_UNKNOWN_WARNING).assertDoesNotExist()
    }

    @Test
    fun lotRowShowsALossWithAMinusSign() {
        compose.setContent {
            MaterialTheme { LotRow(LotAnalytics(lot(cost = 120_00L), 100_00L, -20_00L, -16.6667), onEdit = {}, onDelete = {}) }
        }

        compose.onNodeWithText("-$20.00 -16.67%").assertExists()
    }

    @Test
    fun lotRowWithoutAPriceHidesMarketValueAndShowsNotes() {
        compose.setContent {
            MaterialTheme {
                LotRow(LotAnalytics(lot(purpose = null, notes = "gift from grandma"), null, null, null), onEdit = {}, onDelete = {})
            }
        }

        compose.onNodeWithText("Market Value").assertDoesNotExist()
        compose.onNodeWithText("No purpose").assertExists()
        compose.onNodeWithText("gift from grandma").assertExists()
    }

    @Test
    fun lotRowLargeCostUsesThousandsSeparators() {
        compose.setContent {
            MaterialTheme { LotRow(LotAnalytics(lot(cost = 123_456_789L, shares = 1234.5), null, null, null), onEdit = {}, onDelete = {}) }
        }

        compose.onNodeWithText("$1,234,567.89").assertExists()
        compose.onNodeWithText("1,234.5000").assertExists()
    }

    @Test
    fun lotRowEditAndDeleteButtonsCallBack() {
        var edits = 0
        var deletes = 0
        compose.setContent {
            MaterialTheme { LotRow(LotAnalytics(lot(), null, null, null), onEdit = { edits++ }, onDelete = { deletes++ }) }
        }

        compose.onNodeWithContentDescription("Edit lot").performClick()
        compose.onNodeWithContentDescription("Delete lot").performClick()

        assertEquals(1, edits)
        assertEquals(1, deletes)
    }

    // --- LotEditorDialog ---

    private data class Saved(
        val date: LocalDate, val purpose: String?, val shares: Double, val cost: Long, val notes: String?,
        val paidFromCash: Boolean = false
    )

    private fun showEditor(onSave: (Saved) -> Unit, shares: String = "", cost: String = "", showPaidFromCash: Boolean = false) {
        compose.setContent {
            MaterialTheme {
                LotEditorDialog(
                    title = "Add Lot", initialDate = LocalDate(2025, 3, 31), initialPurpose = "",
                    initialShares = shares, initialCostBasis = cost, initialNotes = "",
                    showPaidFromCash = showPaidFromCash,
                    onDismiss = {}, onConfirm = { d, p, s, c, n, cash -> onSave(Saved(d, p, s, c, n, cash)) }
                )
            }
        }
    }

    @Test
    fun editorSaveIsDisabledUntilSharesAndCostAreValid() {
        showEditor({})

        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Shares *").performTextInput("2.5")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Cost Basis *").performTextInput("abc")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("abc").performTextReplacement("1,234.56")
        compose.onNodeWithText("Save").assertIsEnabled()
    }

    @Test
    fun editorRejectsZeroAndNegativeShares() {
        showEditor({}, cost = "10.00")

        compose.onNodeWithText("Shares *").performTextInput("0")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("0").performTextReplacement("-3")
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun editorSavesParsedCentsAndTurnsBlankTextIntoNull() {
        var saved: Saved? = null
        showEditor({ saved = it })

        compose.onNodeWithText("Shares *").performTextInput("2.5")
        compose.onNodeWithText("Cost Basis *").performTextInput("1,234.56")
        compose.onNodeWithText("Purpose / Lot Label").performTextInput("   ")
        compose.onNodeWithText("Save").performClick()

        assertEquals(Saved(LocalDate(2025, 3, 31), null, 2.5, 1_234_56L, null), saved)
    }

    // --- paid from cash (TODO 0.4) ---

    @Test
    fun aNewLotIsPaidFromTheAccountsCashByDefault() {
        var saved: Saved? = null
        showEditor({ saved = it }, shares = "2", cost = "300", showPaidFromCash = true)

        compose.onNodeWithText("Paid from this account's cash").assertIsOn()
        compose.onNodeWithText("Save").performClick()

        assertEquals(true, saved?.paidFromCash)
    }

    @Test
    fun uncheckingPaidFromCashEntersALotAlreadyHeld() {
        var saved: Saved? = null
        showEditor({ saved = it }, shares = "2", cost = "300", showPaidFromCash = true)

        compose.onNodeWithText("Paid from this account's cash").performClick()
        compose.onNodeWithText("Paid from this account's cash").assertIsOff()
        compose.onNodeWithText("Save").performClick()

        assertEquals(false, saved?.paidFromCash)
    }

    @Test
    fun editingALotDoesNotOfferPaidFromCash() {
        showManager(listOf(LotAnalytics(lot(id = 42), null, null, null)))

        compose.onNodeWithContentDescription("Edit lot").performClick()

        compose.onNodeWithText("Edit Lot").assertExists()
        compose.onNodeWithText("Paid from this account's cash").assertDoesNotExist()
    }

    // --- ManageLotsDialog ---

    private val calls = mutableListOf<String>()

    private fun showManager(analytics: List<LotAnalytics>) {
        compose.setContent {
            MaterialTheme {
                ManageLotsDialog(
                    holding = vti,
                    analytics = analytics,
                    onDismiss = { calls += "dismiss" },
                    onAddLot = { d, p, s, c, n, cash -> calls += listOf("add", d, p, s, c, n, cash).joinToString(" ") },
                    onUpdateLot = { l, d, p, s, c, n -> calls += listOf("update", l.id, d, p, s, c, n).joinToString(" ") },
                    onDeleteLot = { calls += "delete $it" }
                )
            }
        }
    }

    @Test
    fun managerWithNoLotsSaysSo() {
        showManager(emptyList())

        compose.onNodeWithText("Lots · VTI").assertExists()
        compose.onNodeWithText("No lots recorded for this holding yet.").assertExists()
    }

    @Test
    fun managerAddsALotThroughTheEditor() {
        showManager(emptyList())

        compose.onNodeWithText("Add Lot").performClick()
        compose.onNodeWithText("Shares *").performTextInput("3")
        compose.onNodeWithText("Cost Basis *").performTextInput("99.99")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        assertEquals(1, calls.size)
        assertEquals(true, calls.single().startsWith("add "))
        assertEquals(true, calls.single().endsWith(" null 3.0 9999 null true"))
        compose.onNodeWithText("Shares *").assertDoesNotExist() // the editor closed
    }

    @Test
    fun managerEditsAnExistingLotPrefilledWithItsValues() {
        showManager(listOf(LotAnalytics(lot(id = 42, shares = 2.0, cost = 150_00L, purpose = "Roth"), null, null, null)))

        compose.onNodeWithContentDescription("Edit lot").performClick()
        compose.onNodeWithText("Edit Lot").assertExists()
        compose.onNodeWithText("Shares *").assert(androidx.compose.ui.test.hasText("2.0000"))
        compose.onNodeWithText("150.00").performTextReplacement("175.25")
        compose.onNodeWithText("Save").performClick()

        assertEquals(listOf("update 42 2024-02-29 Roth 2.0 17525 null"), calls)
    }

    @Test
    fun managerDeletesTheChosenLot() {
        showManager(
            listOf(
                LotAnalytics(lot(id = 1), null, null, null),
                LotAnalytics(lot(id = 2, purpose = "Second"), null, null, null)
            )
        )

        compose.onAllNodesWithContentDescription("Delete lot")[1].performClick()
        assertEquals(emptyList(), calls, "asks first")
        compose.onNodeWithText("Delete").performClick()

        assertEquals(listOf("delete 2"), calls)
    }

    @Test
    fun managerDoneDismisses() {
        showManager(emptyList())

        compose.onNodeWithText("Done").performClick()

        assertEquals(listOf("dismiss"), calls)
    }

    // --- selling (TODO 3.1) ---

    private val sales = mutableListOf<SaleInput>()

    private fun showSell(lots: List<HoldingLot>) {
        compose.setContent {
            MaterialTheme {
                SellSharesDialog(
                    symbol = "VTI", lots = lots, initialDate = LocalDate(2025, 3, 3),
                    onDismiss = { calls += "dismiss" }, onConfirm = { sales += it }
                )
            }
        }
    }

    @Test
    fun managerSellsSharesOldestFirstAndDepositsTheProceedsByDefault() {
        compose.setContent {
            MaterialTheme {
                ManageLotsDialog(
                    holding = vti,
                    analytics = listOf(LotAnalytics(lot(id = 1, shares = 2.0), null, null, null)),
                    onDismiss = {}, onAddLot = { _, _, _, _, _, _ -> }, onUpdateLot = { _, _, _, _, _, _ -> }, onDeleteLot = {},
                    onSell = { sales += it }
                )
            }
        }

        compose.onNodeWithText("Sell Shares").performClick()
        compose.onNodeWithText("Sell VTI").assertExists()
        compose.onNodeWithText("Oldest lots first (FIFO)").assertIsSelected()
        compose.onNodeWithText("Deposit proceeds to this account's cash").assertIsOn()
        compose.onNodeWithText("Shares Sold *").performTextInput("1.5")
        compose.onNodeWithText("Proceeds after fees *").performTextInput("1,300.25")
        compose.onNodeWithText("Record Sale").performClick()
        compose.waitForIdle()

        val sale = sales.single()
        assertEquals(1.5, sale.shares)
        assertEquals(1_300_25L, sale.proceeds)
        assertEquals(null, sale.lotId)
        assertEquals(true, sale.depositToCash)
        compose.onNodeWithText("Sell VTI").assertDoesNotExist() // the dialog closed
    }

    @Test
    fun aSaleCanComeFromAChosenLotWithoutDepositingTheProceeds() {
        showSell(listOf(lot(id = 1, shares = 2.0, purpose = "Roth"), lot(id = 2, shares = 3.0, purpose = "Taxable")))

        compose.onNodeWithText("February 29, 2024 · 3.0000 sh · Taxable").performClick()
        compose.onNodeWithText("Deposit proceeds to this account's cash").performClick()
        compose.onNodeWithText("Shares Sold *").performTextInput("3")
        compose.onNodeWithText("Proceeds after fees *").performTextInput("0")
        compose.onNodeWithText("Record Sale").performClick()

        assertEquals(listOf(SaleInput(LocalDate(2025, 3, 3), 3.0, 0L, 2L, false)), sales)
    }

    @Test
    fun recordSaleIsDisabledForMoreSharesThanTheChosenLotsHold() {
        showSell(listOf(lot(id = 1, shares = 2.0, purpose = "Roth"), lot(id = 2, shares = 3.0, purpose = "Taxable")))

        compose.onNodeWithText("5.0000 shares available").assertExists()
        compose.onNodeWithText("Proceeds after fees *").performTextInput("100")
        compose.onNodeWithText("Shares Sold *").performTextInput("4")
        compose.onNodeWithText("Record Sale").assertIsEnabled()
        compose.onNodeWithText("February 29, 2024 · 2.0000 sh · Roth").performClick()
        compose.onNodeWithText("2.0000 shares available").assertExists()
        compose.onNodeWithText("Record Sale").assertIsNotEnabled()
        compose.onNodeWithText("Oldest lots first (FIFO)").performClick()
        compose.onNodeWithText("Record Sale").assertIsEnabled()
    }

    @Test
    fun aLotWithAnUnknownPurchaseDateIsMarkedInTheSellChoices() {
        showSell(listOf(lot(id = 1, shares = 2.0, purpose = "Migrated lot").copy(dateUnknown = true)))

        compose.onNodeWithText("February 29, 2024 · 2.0000 sh · Migrated lot · date unknown").assertExists()
    }

    @Test
    fun aSaleFromAnUnknownDateLotSaysTheDateIsUnknown() {
        val sold = LocalDateTime(2025, 3, 3, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        val sale = LotSale(
            id = 1, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = sold,
            shares = 1.0, costBasis = 100_00L, proceeds = 120_00L, lotPurpose = "Migrated lot", dateUnknown = true
        )
        compose.setContent { MaterialTheme { SaleRow(sale) } }

        compose.onNodeWithText("Bought February 29, 2024 (date unknown) · Migrated lot").assertExists()
    }

    @Test
    fun lotsBoughtAfterTheSaleDateAreNotAvailable() {
        val later = lot(id = 3, shares = 4.0).copy(acquiredDate = LocalDateTime(2025, 6, 1, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds())
        showSell(listOf(lot(id = 1, shares = 2.0), later))

        compose.onNodeWithText("2.0000 shares available").assertExists()
    }

    @Test
    fun managerListsRecordedSalesWithTheirGainOrLoss() {
        val sold = LocalDateTime(2025, 3, 3, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        compose.setContent {
            MaterialTheme {
                ManageLotsDialog(
                    holding = vti,
                    analytics = listOf(LotAnalytics(lot(id = 1), null, null, null)),
                    onDismiss = {}, onAddLot = { _, _, _, _, _, _ -> }, onUpdateLot = { _, _, _, _, _, _ -> }, onDeleteLot = {},
                    sales = listOf(
                        LotSale(id = 1, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = sold, shares = 1.0,
                            costBasis = 100_00L, proceeds = 150_00L, lotPurpose = "Roth"),
                        LotSale(id = 2, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = sold, shares = 0.5,
                            costBasis = 80_00L, proceeds = 60_00L)
                    ),
                    onSell = {}
                )
            }
        }

        compose.onNodeWithText("Sales").assertExists()
        compose.onNodeWithText("Sold 1.0000 on March 3, 2025").assertExists()
        compose.onNodeWithText("Bought February 29, 2024 · Roth").assertExists()
        compose.onNodeWithText("+$50.00").assertExists()
        compose.onNodeWithText("-$20.00").assertExists()
    }

    // --- undoing a sale (TODO 3.5) ---

    private val soldOn = LocalDateTime(2025, 3, 3, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()

    private fun showSales(sales: List<LotSale>, undone: MutableList<Long>) {
        compose.setContent {
            MaterialTheme {
                ManageLotsDialog(
                    holding = vti,
                    analytics = listOf(LotAnalytics(lot(id = 1), null, null, null)),
                    onDismiss = {}, onAddLot = { _, _, _, _, _, _ -> }, onUpdateLot = { _, _, _, _, _, _ -> }, onDeleteLot = {},
                    sales = sales,
                    onSell = {},
                    onUndoSale = { undone += it }
                )
            }
        }
    }

    @Test
    fun undoingASaleConfirmsTheWholeSaleAndItsDepositFirst() {
        val undone = mutableListOf<Long>()
        showSales(listOf(
            LotSale(id = 11, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = soldOn, shares = 1.0,
                costBasis = 100_00L, proceeds = 150_00L, saleGroupId = 11, cashTransactionId = 40),
            LotSale(id = 12, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = soldOn, shares = 0.5,
                costBasis = 80_00L, proceeds = 60_00L, saleGroupId = 11, cashTransactionId = 40)
        ), undone)

        compose.onAllNodesWithText("Undo")[1].performClick()

        compose.onNodeWithText("Undo Sale?").assertExists()
        compose.onNodeWithText(
            "Puts the 1.5000 shares of VTI sold on March 3, 2025 back in the 2 lots they came from and deletes the sale's record.",
            substring = true
        ).assertExists()
        compose.onNodeWithText("The \$210.00 \"Sell VTI\" deposit is removed from this account's cash.", substring = true).assertExists()
        compose.onNodeWithText("Undo Sale").performClick()
        compose.waitForIdle()

        assertEquals(listOf(12L), undone)
        compose.onNodeWithText("Undo Sale?").assertDoesNotExist()
    }

    @Test
    fun cancellingTheUndoKeepsTheSale() {
        val undone = mutableListOf<Long>()
        showSales(listOf(
            LotSale(id = 11, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = soldOn, shares = 1.0,
                costBasis = 100_00L, proceeds = 150_00L, saleGroupId = 11)
        ), undone)

        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("No cash deposit was recorded with this sale.", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals(emptyList(), undone)
        compose.onNodeWithText("Undo Sale?").assertDoesNotExist()
    }

    @Test
    fun aSaleFromBeforeUndoSupportSaysItsDepositStaysInTheRegister() {
        val undone = mutableListOf<Long>()
        showSales(listOf(
            LotSale(id = 3, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = soldOn, shares = 1.0,
                costBasis = 100_00L, proceeds = 150_00L)
        ), undone)

        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("back in the lot they came from", substring = true).assertExists()
        compose.onNodeWithText("recorded before undo was available", substring = true).assertExists()
        compose.onNodeWithText("Undo Sale").performClick()

        assertEquals(listOf(3L), undone)
    }

    @Test
    fun salesHaveNoUndoButtonWithoutAnUndoAction() {
        compose.setContent {
            MaterialTheme {
                ManageLotsDialog(
                    holding = vti,
                    analytics = listOf(LotAnalytics(lot(id = 1), null, null, null)),
                    onDismiss = {}, onAddLot = { _, _, _, _, _, _ -> }, onUpdateLot = { _, _, _, _, _, _ -> }, onDeleteLot = {},
                    sales = listOf(LotSale(id = 3, accountId = 1, symbol = "VTI", acquiredDate = leapDay, saleDate = soldOn,
                        shares = 1.0, costBasis = 100_00L, proceeds = 150_00L))
                )
            }
        }

        compose.onNodeWithText("Sold 1.0000 on March 3, 2025").assertExists()
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    fun cancellingTheEditorAddsNothing() {
        showManager(emptyList())

        compose.onNodeWithText("Add Lot").performClick()
        compose.onNodeWithText("Shares *").performTextInput("3")
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Shares *").assertDoesNotExist()
        assertEquals(emptyList(), calls)
    }

    @Test
    fun aLotThatCostNothingCanBeSaved() {
        var saved: Saved? = null
        showEditor({ saved = it }, shares = "2", cost = "0.00")

        compose.onNodeWithText("Save").performClick()

        assertEquals(0L, saved?.cost)
        assertEquals(2.0, saved?.shares)
    }

    @Test
    fun cancellingTheDeleteKeepsTheLot() {
        showManager(listOf(LotAnalytics(lot(id = 1), null, null, null)))

        compose.onNodeWithContentDescription("Delete lot").performClick()
        assertEquals(emptyList(), calls)
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Delete this lot?").assertDoesNotExist()
        assertEquals(emptyList(), calls)
    }
}
